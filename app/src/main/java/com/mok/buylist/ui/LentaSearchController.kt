package com.mok.buylist.ui

import com.mok.buylist.data.LentaProduct
import com.mok.buylist.data.nameKeyOf
import com.mok.buylist.data.CatalogSearchQuery
import com.mok.buylist.data.isBarcodeSearch
import com.mok.buylist.data.mergeLentaDetails
import com.mok.buylist.data.parsePriceKopecks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal data class LentaSearchState(
    val local: List<LentaProduct> = emptyList(),
    val online: List<LentaProduct> = emptyList(),
    val loading: Boolean = false,
    val failed: Boolean = false,
    val started: Boolean = false,
    val hasMore: Boolean = false,
    val complete: Boolean = false,
    val stalled: Boolean = false,
    val pagesLoaded: Int = 0,
    val pending: Boolean = false,
    val paused: Boolean = false,
    val requestQuery: String = "",
    val requestAddress: String = "",
    val failureMessage: String? = null,
)

internal class LentaSearchController(
    private val search: suspend (String, String, Int, Long) -> List<LentaProduct>,
    private val scope: CoroutineScope,
    private val barcodeAliases: (Long) -> Set<String> = { emptySet() },
) {
    internal var batchSize = 20
    val state = MutableStateFlow(LentaSearchState())
    private var job: Job? = null
    private var query = ""
    private var address = ""
    private var savedIds: Set<Long> = emptySet()
    private var nextPage = 1
    private var storeId = 0L
    private val seenIds = HashSet<Long>()
    private val serverMatchedSavedIds = HashSet<Long>()
    private var fullSearch = false
    private var onlineOnly = false
    private var initialized = false
    private var otherLocalMatches = false
    private var autoSearch = false

    fun update(query: String, address: String, saved: List<LentaProduct>, onlineOnly: Boolean, fullSearch: Boolean = false, otherLocalMatches: Boolean = false, autoSearch: Boolean = false) {
        val trimmed = query.trim()
        val newSavedIds = saved.mapTo(HashSet()) { it.id }
        val reset = !initialized || this.query != trimmed ||
            this.address != address || this.onlineOnly != onlineOnly || this.autoSearch != autoSearch
        initialized = true
        if (reset) {
            job?.cancel()
            serverMatchedSavedIds.clear()
        }
        this.query = trimmed
        this.onlineOnly = onlineOnly
        this.fullSearch = fullSearch
        this.otherLocalMatches = otherLocalMatches
        this.autoSearch = autoSearch
        this.address = address
        savedIds = newSavedIds
        val key = nameKeyOf(trimmed)
        val search = CatalogSearchQuery(trimmed)
        val aliases = if (onlineOnly || key.length < 2 || !search.needsBarcodeLookup) emptyMap() else saved.associate { it.id to barcodeAliases(it.id) }
        val local = if (onlineOnly || key.length < 2) emptyList() else saved.mapNotNull { product ->
            val codes = aliases[product.id].orEmpty()
            if (!search.matches(product.name, product.pack, codes) && product.id !in serverMatchedSavedIds) null
            else Triple(product, search.rank(product.name, product.pack, codes), nameKeyOf(product.name))
        }.sortedWith(compareBy<Triple<LentaProduct, Int, String>> { it.second }
            .thenBy { it.third }.thenBy { it.first.id }).map { it.first }
        if (!reset) {
            // Saved products and barcode aliases may change while paging.
            // Do not discard the current server cursor or cancel an in-flight request.
            val current = state.value
            val newlySaved = current.online.filter { it.id in newSavedIds }
            if (!onlineOnly) serverMatchedSavedIds.addAll(newlySaved.map { it.id })
            val live = (current.local.filter { it.id in serverMatchedSavedIds } + newlySaved)
                .associateBy { it.id }
            val refreshed = (local + newlySaved).distinctBy { it.id }.map { stored ->
                val offer = live[stored.id]
                if (offer != null && offer.address == address &&
                    offer.channel == "locc" && parsePriceKopecks(offer.price) != null &&
                    offer.fetchedAt >= stored.fetchedAt)
                    mergeLentaDetails(stored, offer, updatePrice = true)
                else stored
            }
            state.value = current.copy(
                local = if (onlineOnly) local else refreshed,
                online = current.online.filterNot { it.id in newSavedIds },
            )
            // A local result can disappear after a concurrent catalog update.
            // Start the fallback only if the user has not paused or started it.
            if (key.length >= 2 && address.isNotBlank() && !current.started && !current.pending &&
                !current.loading && !current.paused && !current.complete &&
                (autoSearch || fullSearch || onlineOnly || (local.isEmpty() && !otherLocalMatches))) {
                state.value = state.value.copy(pending = true)
                job = scope.launch { delay(500); fetch() }
            }
            return
        }
        nextPage = 1
        storeId = 0
        seenIds.clear()
        state.value = LentaSearchState(local = local, requestQuery = trimmed, requestAddress = address)
        if (key.length >= 2 && address.isNotBlank() && (autoSearch || fullSearch || onlineOnly || (local.isEmpty() && !otherLocalMatches))) {
            state.value = state.value.copy(pending = true)
            job = scope.launch { delay(500); fetch() }
        }
    }

    fun setFullSearch(enabled: Boolean) {
        if (fullSearch == enabled) return
        fullSearch = enabled
        if (enabled && !state.value.complete && !state.value.loading) searchOnline()
    }

    fun searchOnline() {
        if (state.value.loading || state.value.complete || query.length < 2 || address.isBlank()) return
        job?.cancel()
        state.value = state.value.copy(pending = false, loading = true, paused = false, failed = false)
        job = scope.launch { fetch() }
    }

    fun stop() {
        if (!state.value.loading && !state.value.pending) return
        job?.cancel()
        state.value = state.value.copy(loading = false, pending = false, paused = true, failed = false, hasMore = true)
    }

    private suspend fun fetch() {
        state.value = state.value.copy(loading = true, pending = false, paused = false, failed = false, started = true, stalled = false, hasMore = true)
        var skipped = 0
        var repeatedPages = 0
        var pagesThisBatch = 0
        var addedThisBatch = 0
        try {
            while (true) {
                coroutineContext.ensureActive()
                val page = nextPage
                val response = withTimeoutOrNull(45_000L) { search(query, address, page, storeId) }
                    ?: error("Время ожидания ответа истекло")
                pagesThisBatch++
                coroutineContext.ensureActive()
                if (response.isEmpty()) {
                    state.value = state.value.copy(loading = false, hasMore = false, complete = true, failed = false)
                    return
                }
                if (storeId == 0L) storeId = response.first().storeId
                val fresh = response.filter { it.id > 0 && it.id !in seenIds }.distinctBy { it.id }
                nextPage = page + 1
                seenIds.addAll(fresh.map { it.id })
                // MCP already searches its catalog, including categories and brand aliases
                // that may not be present in a product's display name.
                val relevant = fresh
                // Keep existing IDs excluded from the online add-to-catalog screen.
                // In combined search, refresh a saved match with the live store result.
                val current = state.value
                val replacements = if (onlineOnly) emptyMap() else relevant.associateBy { it.id }
                val savedMatches = if (onlineOnly) emptyList() else relevant.filter { it.id in savedIds }
                serverMatchedSavedIds.addAll(savedMatches.map { it.id })
                val local = (current.local.map { replacements[it.id] ?: it } + savedMatches).distinctBy { it.id }
                val added = relevant.filter { it.id !in savedIds }
                state.value = current.copy(
                    local = local,
                    online = current.online + added,
                    pagesLoaded = page,
                )
                if (fresh.isEmpty()) repeatedPages++ else repeatedPages = 0
                addedThisBatch += added.size
                if (added.isEmpty()) skipped++ else skipped = 0
                // No total-page limit: even five consecutive irrelevant pages may
                // precede a relevant product. Only identical/overlapping pages with
                // no new IDs trigger a recoverable guard in full search.
                if ((fullSearch || batchSize > 1) && repeatedPages >= 5) {
                    state.value = state.value.copy(loading = false, stalled = true, hasMore = true)
                    return
                }
                if (!fullSearch && (addedThisBatch >= batchSize || isBarcodeSearch(query) && added.isNotEmpty() || (batchSize == 1 && skipped >= 5))) {
                    state.value = state.value.copy(loading = false, hasMore = true)
                    return
                }
                // A batch is resumable, not a limit on the total number of pages.
                if (pagesThisBatch >= 30) {
                    state.value = state.value.copy(loading = false, paused = true, hasMore = true)
                    return
                }
                if (fullSearch || batchSize > 1) delay(100)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            val message = lentaSearchFailureMessage(e)
            runCatching { android.util.Log.w("LentaSearch", "Page $nextPage: ${e.javaClass.simpleName}: $message") }
            state.value = state.value.copy(loading = false, failed = true, hasMore = true, failureMessage = message)
        }
    }
}

internal fun lentaSearchFailureMessage(error: Exception): String {
    val httpStatus = Regex("^HTTP ([1-5][0-9]{2})$").matchEntire(error.message.orEmpty())
        ?.groupValues?.get(1)?.toIntOrNull()
    return when {
        error is java.net.UnknownHostException -> "Не удалось определить адрес сервера Ленты (DNS)."
        error is java.net.SocketTimeoutException || error.message == "Время ожидания ответа истекло" ->
            "Сервер Ленты не ответил вовремя. Повторите поиск."
        error is javax.net.ssl.SSLException -> "Ошибка защищённого соединения с сервером Ленты (TLS)."
        error is java.net.ConnectException -> "Не удалось подключиться к серверу Ленты."
        httpStatus == 429 -> "Лента ограничила количество запросов (HTTP 429). Повторите позже."
        httpStatus != null && httpStatus >= 500 -> "Ошибка сервера Ленты (HTTP $httpStatus). Повторите позже."
        httpStatus != null -> "Лента отклонила запрос (HTTP $httpStatus)."
        error is org.json.JSONException -> "Сервер Ленты вернул ответ неожиданного формата."
        error.message == "В ответе MCP нет JSON-RPC сообщения" -> "Сервер Ленты не вернул ответ MCP."
        error.message == "Укажите ID магазина Ленты в настройках" -> error.message.orEmpty()
        error.message == "Магазин в ответе изменился" -> "Лента вернула другой магазин. Проверьте адрес магазина."
        error.message == "Ошибка сервиса" || error.message == "Не удалось получить товары" ->
            "Сервис Ленты вернул ошибку поиска товаров."
        else -> "${error.javaClass.simpleName}: ${error.message.orEmpty().ifBlank { "Причина не указана" }.take(350)}"
    }
}
