package com.mok.buylist.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mok.buylist.data.AppUser
import com.mok.buylist.data.ArchivedList
import com.mok.buylist.data.Profile
import com.mok.buylist.data.ShoppingItem
import com.mok.buylist.data.CustomProductBarcode
import com.mok.buylist.data.CustomProduct
import com.mok.buylist.data.ShoppingStore
import com.mok.buylist.data.nameKeyOf
import com.mok.buylist.repository
import com.mok.buylist.userProfile
import com.mok.buylist.lentaCatalog
import com.mok.buylist.data.PricedLine
import com.mok.buylist.data.ShoppingTotals
import com.mok.buylist.data.calculateShoppingTotals
import com.mok.buylist.data.decodePurchaseEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

enum class RowState {
    ACTIVE,

    /** Только что куплен: строка ещё на месте, на ней можно отменить покупку. */
    BOUGHT,

    /** Только что удалён свайпом: строка ещё на месте, на ней можно вернуть товар. */
    REMOVED,
}

data class ListRow(val item: ShoppingItem, val state: RowState)

/** Сколько куплено из всего текущего списка. */
data class Progress(val bought: Int, val total: Int)

data class BatchPriceRefresh(
    val completed: Int, val total: Int, val failed: Int, val running: Boolean,
    val missingBarcodes: Int = 0, val missingPrices: Int = 0,
    val stopping: Boolean = false, val stopped: Boolean = false,
    val addressChanged: Boolean = false,
) {
    internal fun summary(): String = buildList {
        val updated = (completed - failed).coerceAtLeast(0)
        add(when {
            addressChanged -> "Обновление остановлено: адрес магазина изменился"
            stopped -> "Обновление остановлено"
            else -> "Данные каталога обновлены"
        } + ": $updated из $total")
        if (failed > 0) add("ошибок: $failed")
        if (missingBarcodes > 0) add("без штрихкода: $missingBarcodes")
        if (missingPrices > 0) add("без новой цены: $missingPrices")
    }.joinToString(" · ")
}

/** Сколько миллисекунд после покупки или удаления на строке остаётся кнопка «Отменить». */
private const val UNDO_WINDOW_MS = 1_500L

/** Живые товары плюс только что купленные или удалённые, в том же порядке, что и в базе (новые сверху). */
internal fun mergeRows(active: List<ShoppingItem>, recent: List<ListRow>): List<ListRow> {
    val activeIds = active.mapTo(HashSet()) { it.id }
    val finished = recent.filter { it.item.id !in activeIds }
    return (active.map { ListRow(it, RowState.ACTIVE) } + finished)
        .sortedByDescending { it.item.createdAt }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ShoppingViewModel internal constructor(application: Application, private val workspace: com.mok.buylist.cloud.CloudWorkspace?) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, (application as com.mok.buylist.ShoppingApp).cloud.workspace.value)
    private val app = application as com.mok.buylist.ShoppingApp
    private val workspaceNamespace = workspace?.namespace.orEmpty()
    private val repository = workspace?.repository ?: app.localRepository
    internal val lenta = workspace?.catalog ?: app.localCatalog
    private val journal = ActionJournal.get(application, workspaceNamespace)
    private val actionMutex = kotlinx.coroutines.sync.Mutex()
    private var widgetJob: Job? = null

    private fun scheduleWidget() {
        widgetJob?.cancel()
        widgetJob = viewModelScope.launch {
            delay(150)
            try {
                repository.refreshWidget()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.w("ShoppingWidget", "Не удалось обновить виджет", error)
            }
        }
    }

    private val receiptLookupMutex = kotlinx.coroutines.sync.Mutex()
    private val accountJournal = workspace?.userId?.let { ActionJournal.get(application, "account-$it") }
    internal val actions = accountJournal?.let { account ->
        combine(journal.entries, account.entries) { list, shared ->
            (list + shared).sortedByDescending { it.at }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, (journal.entries.value + account.entries.value).sortedByDescending { it.at })
    } ?: journal.entries
    private val plannedPrefs = application.getSharedPreferences("planned_shopping_stores" + workspaceNamespace, android.content.Context.MODE_PRIVATE)
    private val sharedListItems = repository.observeAllItems()
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .shareIn(viewModelScope, SharingStarted.Eagerly, replay = 1)
    internal val plannedStores = sharedListItems.map { items ->
        items.asSequence().filter { it.plannedStoreId.isNotBlank() }.associate { it.id to it.plannedStoreId }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    internal data class ProductStoreRequest(val name: String, val prices: List<ProductShopPrice>, val add: (String?) -> Unit)
    internal val customStoreRequest = MutableStateFlow<ProductStoreRequest?>(null)

    init {
        viewModelScope.launch { actionMutex.withLock {
            val previous = plannedPrefs.all.mapNotNull { (id, value) -> (value as? String)?.let { id to it } }.toMap()
            if (previous.isNotEmpty()) {
                repository.importPlannedStores(previous)
                plannedPrefs.edit().clear().apply()
            }
        } }
    }

    private val activeItems: StateFlow<List<ShoppingItem>?> = repository.observeItems()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Купленные и удалённые товары, чьи строки ещё показывают «Отменить». */
    private val recent = MutableStateFlow<List<ListRow>>(emptyList())
    private val undoTimers = HashMap<String, Job>()

    /** null — список ещё загружается. */
    val rows: StateFlow<List<ListRow>?> = combine(activeItems, recent) { active, recent ->
        active?.let { mergeRows(it, recent) }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * Сколько куплено из текущего списка. Когда всё куплено и окно отмены закрылось, список уходит в архив,
     * а прогресс пропадает (total = 0), вместо вечного «3 из 3».
     */
    val progress: StateFlow<Progress> = combine(activeItems, repository.observeBoughtCount(), recent) { active, bought, recent ->
        if (active.isNullOrEmpty() && bought == 0) {
            Progress(0, 0)
        } else {
            Progress(bought = bought, total = bought + (active?.size ?: 0))
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Progress(0, 0))

    val customProducts: StateFlow<List<CustomProduct>> = repository.observeCustomProducts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val customBarcodes: StateFlow<List<CustomProductBarcode>> = repository.observeCustomBarcodes()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    internal val magnitOffers = app.catalogSearchSettings.forAccount(workspace?.userId)
        .map { it.magnitStoreCode }
        .distinctUntilChanged()
        .flatMapLatest { outlet ->
            kotlinx.coroutines.flow.flow {
                // Invalidate the previous outlet immediately, before the new SQL query completes.
                emit(emptyList<com.mok.buylist.data.OutletPriceObservation>())
                repository.observeLatestOutletPrices("magnit", outlet).collect { emit(it) }
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val storeProducts: StateFlow<List<com.mok.buylist.data.StoreProduct>> =
        repository.observeStoreProducts()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val stores: StateFlow<List<ShoppingStore>> = repository.observeStores()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val archive: StateFlow<List<ArchivedList>> = repository.observeArchive()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    internal val archivedPurchaseProjection = repository.observeArchivedPurchaseProjection()
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000, replayExpirationMillis = 0), emptyList())

    val bought: StateFlow<List<ShoppingItem>> = repository.observeBought()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    internal val catalogRedirects = repository.observeCatalogRedirects()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    private class IdentityMemo {
        private var previous: List<Any?>? = null

        private fun same(a: List<Any?>, b: List<Any?>): Boolean {
            if (a[4] != b[4] || a[2] != b[2] || a[3] != b[3] || a[6] != b[6]) return false
            return equalRows<com.mok.buylist.data.LentaProduct>(a[0], b[0]) { x, y ->
                x.id == y.id && x.name == y.name && x.ean == y.ean && x.isWeighted == y.isWeighted && x.pack == y.pack
            } && equalRows<com.mok.buylist.data.CustomProduct>(a[1], b[1]) { x, y ->
                x.id == y.id && x.name == y.name && x.barcode == y.barcode && x.isWeighted == y.isWeighted &&
                    x.deleted == y.deleted && (x.estimatedPriceKopecks == null) == (y.estimatedPriceKopecks == null)
            } && equalRows<com.mok.buylist.data.StoreProduct>(a[5], b[5]) { x, y ->
                x.storeId == y.storeId && x.productKey == y.productKey && x.deleted == y.deleted &&
                    (x.priceKopecks == null) == (y.priceKopecks == null)
            }
        }

        private inline fun <reified T> equalRows(left: Any?, right: Any?, matches: (T, T) -> Boolean): Boolean {
            if (left === right) return true
            val a = left as List<*>
            val b = right as List<*>
            if (a.size != b.size) return false
            for (i in a.indices) {
                if (a[i] !== b[i] && !matches(a[i] as T, b[i] as T)) return false
            }
            return true
        }
        private var aliases = emptyMap<String, String>()

        fun resolve(inputs: List<Any?>, build: () -> Map<String, String>): Map<String, String> {
            if (previous?.let { same(it, inputs) } != true) {
                aliases = build()
            }
            previous = inputs
            return aliases
        }
    }

    // Only the single upstream collector of shareIn accesses this cache.
    private val identityMemo = IdentityMemo()
    private val catalogIdentityInputs = combine(
        combine(lenta.products, customProducts, customBarcodes, lenta.barcodeRows, catalogRedirects) { products, custom, customCodes, lentaCodes, redirects ->
            val project = { links: List<com.mok.buylist.data.StoreProduct>, shops: List<ShoppingStore> ->
                val inputs = listOf(products, custom, lentaCodes, customCodes, redirects, links, shops)
                products to identityMemo.resolve(inputs) {
                    com.mok.buylist.data.receiptAwareCatalogIdentities(products, custom, lentaCodes, customCodes, redirects, links, shops)
                }
            }
            project
        }, storeProducts, stores
    ) { project, links, shops -> project(links, shops) }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()
        .shareIn(viewModelScope, SharingStarted.Eagerly, replay = 1)
    internal val catalogIdentities = catalogIdentityInputs.map { it.second }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val priceInputs = combine(catalogIdentityInputs, lenta.address, magnitOffers) { input, address, offers ->
        Triple(input.first, address, input.second) to offers
    }
    internal val purchaseHistory = combine(archive, bought) { history, purchased ->
        expensePurchases(history, purchased)
    }.flowOn(Dispatchers.Default).shareIn(viewModelScope, SharingStarted.Eagerly, replay = 1)

    internal val shoppingPrices = combine(priceInputs, storeProducts, stores, customProducts,
        purchaseHistory) { input, links, shops, custom, purchases ->
        val (catalog, offers) = input
        ShoppingPriceSnapshot(
            ProductShopPriceIndex(shops, links, purchases, catalog.third, catalog.first, catalog.second, offers, custom),
            catalog.third, custom, shops, catalog.second)
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, null)
    // Re-evaluate undo availability on journal, item, tombstone or catalog identity changes.
    internal val availableUndoIds: StateFlow<Set<String>> =
        combine(actions, sharedListItems, repository.observeUndoTombstones(), priceInputs) { entries, _, _, _ ->
            undoableRecentActions(entries).filter { action ->
                repository.canUndoListAction(action.before, action.after, action.removedAt)
            }.mapTo(HashSet<String>()) { it.id }.toSet()
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000, replayExpirationMillis = 0), emptySet())

    internal val totals: StateFlow<ShoppingTotals> = combine(sharedListItems, shoppingPrices.filterNotNull()) { items, index ->
        val aliases = index.aliases
        val customByKey = index.customByKey
        val lines = items.map { item ->
            val event = if (item.deleted) decodePurchaseEvent(item.purchaseEvent) else null
            val key = if (item.customProductId.isNotBlank()) "custom:${item.customProductId}" else "lenta:${item.productId}"
            val selected = item.plannedStoreId.takeIf { it.isNotBlank() }?.let {
                aliases["store:$it"]?.removePrefix("store:") ?: it
            }
            val preferred = if (item.deleted) null else displayShopPrice(key, index.forItem(item, key, selected), selected)
            val price = if (item.deleted) event?.unitPrice else
                preferred?.priceKopecks ?: customByKey[aliases[key] ?: key]?.estimatedPriceKopecks
                    ?.takeIf { preferred == null && selected == null }
            PricedLine(if (item.deleted) event?.quantity ?: item.quantity else item.quantity,
                item.deleted, price, if (item.deleted) event?.weightGrams else item.weightGrams)
        }
        calculateShoppingTotals(lines)
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), calculateShoppingTotals(emptyList()))

    /** Кнопка остаётся на месте, пока виден активный список. */
    val canFinish: StateFlow<Boolean> = combine(activeItems, bought, recent) { active, items, undo ->
        !active.isNullOrEmpty() || items.isNotEmpty() || undo.isNotEmpty()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val finishEnabled: StateFlow<Boolean> = combine(bought, recent) { items, undo ->
        items.isNotEmpty() && undo.isEmpty()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** null — приложение запущено впервые, имя ещё не спросили. */
    val profile: StateFlow<Profile?> = (workspace?.profile ?: app.localProfile).profile

    /** Все известные пользователи (в том числе те, кого принесла синхронизация): по ним делится статистика. */
    val users: StateFlow<List<AppUser>> = repository.observeUsers()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        // Гостевой профиль создаётся один раз; проекции восстанавливаются при запуске.
        viewModelScope.launch {
            if (workspaceNamespace.isEmpty()) {
                val local = app.localProfile.profile.value
                if (local == null || local.name == "На телефоне") repository.saveProfile("Вы")
            }
            repository.refreshArchitectureProjection()
        }
    }

    val priceRefresh = MutableStateFlow<Pair<Long, String>?>(null)
    val batchPriceRefresh = MutableStateFlow<BatchPriceRefresh?>(null)
    internal val magnitPriceRefresh = MutableStateFlow<Pair<String, String>?>(null)

    private suspend fun updateMagnitOffer(product: CustomProduct): String? =
        updateMagnitOffer(com.mok.buylist.data.customKey(product.id), product.name, product.id)

    private suspend fun updateMagnitOffer(key: String, name: String, previewId: String? = null): String? {
        val article = com.mok.buylist.data.magnitArticleForProduct(key, catalogRedirects.value)
            ?: return "Артикул Магнита не найден"
        val selection = app.lentaAddressSettings.current.value.account
        val settings = app.catalogSearchSettings.forAccount(selection)
        val storeCode = settings.value.magnitStoreCode
        val remote = kotlinx.coroutines.withTimeoutOrNull(60_000L) {
            app.magnitCatalog.refresh(article, name)
        } ?: return "Товар Магнита не найден или истекло время ожидания"
        val issue = actionMutex.withLock {
            if (app.lentaAddressSettings.current.value.account != selection || settings.value.magnitStoreCode != storeCode)
                return@withLock "Магазин изменился. Повторите обновление цены."
            repository.refreshMagnitPrice(key, remote).also { if (it == null) app.cloud.signal() }
        }
        if (issue == null && remote.image.isNotBlank() && previewId != null) {
            CustomProductPreviews.setFromMagnit(app, previewId, remote.image, workspaceNamespace)
        }
        return issue
    }

    internal fun refreshMagnitProduct(productKey: String) {
        if (magnitPriceRefresh.value?.second == "Загрузка" || batchPriceRefresh.value?.running == true) return
        val redirects = catalogRedirects.value
        val target = redirects[productKey] ?: productKey
        val identities = catalogIdentityInputs.replayCache.lastOrNull()?.second ?: catalogIdentities.value
        val shared = identities[target] ?: target
        val candidates = (listOf(target) + identities.filterValues { it == shared }.keys)
            .map { redirects[it] ?: it }.distinct().filter {
                com.mok.buylist.data.magnitArticleForProduct(it, redirects) != null
            }
        val providerKey = candidates.singleOrNull()
        val product = customProducts.value.firstOrNull { com.mok.buylist.data.customKey(it.id) == providerKey && !it.deleted }
        val lentaProduct = lenta.products.value.firstOrNull { "lenta:${it.id}" == providerKey }
        val name = product?.name ?: lentaProduct?.name
        if (providerKey == null || name == null) {
            magnitPriceRefresh.value = shared to "Товар Магнита не найден"
            return
        }
        magnitPriceRefresh.value = shared to "Загрузка"
        viewModelScope.launch {
            val message = try {
                updateMagnitOffer(providerKey, name, product?.id) ?: "Цена Магнита обновлена"
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { "Не удалось обновить цену Магнита" }
            magnitPriceRefresh.value = shared to message
        }
    }

    internal val receiptProductRefresh = MutableStateFlow<Pair<String, String>?>(null)

    internal fun refreshReceiptProduct(productKey: String) {
        if (receiptProductRefresh.value?.second == "Загрузка" || batchPriceRefresh.value?.running == true) return
        val product = customProducts.value.firstOrNull { com.mok.buylist.data.customKey(it.id) == productKey && !it.deleted }
            ?: return
        receiptProductRefresh.value = productKey to "Загрузка"
        viewModelScope.launch {
            val result = try {
                syncReceiptProviderProduct(product) ?: "Товар связан с каталогом"
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { "Не удалось проверить каталог магазина" }
            receiptProductRefresh.value = productKey to result
        }
    }

    private suspend fun syncReceiptProviderProduct(product: CustomProduct, expectedScope: Pair<String, String>? = null): String? =
        receiptLookupMutex.withLock { lookupReceiptProviderProduct(product, expectedScope) }

    private suspend fun lookupReceiptProviderProduct(product: CustomProduct, expectedScope: Pair<String, String>?): String? {
        val chain = repository.receiptProviderChainForProduct(product) ?: return "Карточка требует ручной проверки"
        val account = app.lentaAddressSettings.current.value.account
        val settings = app.catalogSearchSettings.forAccount(account).value
        val address = lenta.address.value
        val scope = if (chain == "lenta") address else settings.magnitStoreCode
        if (scope.isBlank()) return "Выберите магазин"
        if (expectedScope != null && expectedScope != (chain to scope)) return "Магазин изменился"
        fun contextMatches() = app.lentaAddressSettings.current.value.account == account &&
            lenta.address.value == address && app.catalogSearchSettings.forAccount(account).value == settings &&
            (workspace == null || workspace.job.isActive)
        if (!contextMatches()) return "Карточка или магазин изменились"
        val line = com.mok.buylist.data.ReceiptLine(product.name, if (product.isWeighted) 11 else 0, java.math.BigDecimal.ONE, 0, 0, "")
        val resolver = com.mok.buylist.data.CatalogResolver(emptyList(), { query ->
            searchReceiptStoreCatalog(query, chain == "lenta", chain == "magnit", address, settings.magnitStoreCode, ::contextMatches)
        }, searchBarcode = chain == "lenta")
        val match = resolver.providerMatch(line)
        if (!contextMatches()) return "Карточка или магазин изменились"
        val option = match.options.singleOrNull { it.key == match.suggested }
        if (match.lookupFailed || option == null) {
            if (contextMatches()) repository.saveNormalizationEvidence(product,
                com.mok.buylist.data.normalizationEvidence(product, chain, scope, match,
                    if (match.lookupFailed) "unavailable" else if (match.options.isEmpty()) "not-found" else "ambiguous"))
            return if (match.lookupFailed) "Не удалось полностью проверить каталог" else "Товар не найден однозначно в каталоге"
        }
        // Provider details can require network access. Prepare them outside the
        // mutation lock, then verify the context and commit evidence and card together.
        val prepared = option.lenta?.let { lenta.prepareForSave(it) }
        return actionMutex.withLock {
            if (app.lentaAddressSettings.current.value.account != account || lenta.address.value != address ||
                app.catalogSearchSettings.forAccount(account).value != settings ||
                repository.receiptProviderChainForProduct(product) != chain)
                return@withLock "Карточка или магазин изменились"
            if (!contextMatches()) return@withLock "Карточка или магазин изменились"
            val magnit = option.magnit
            var previewId: String? = null
            val result = repository.commitArchiveMutation {
                if (!contextMatches() || repository.receiptProviderChainForProduct(product) != chain)
                    return@commitArchiveMutation "Карточка или магазин изменились"
                val target = when {
                    magnit != null -> {
                        val saved = repository.saveMagnitProduct(magnit)
                            ?: return@commitArchiveMutation "Не удалось сохранить товар Магнита"
                        previewId = saved.custom?.id
                        saved.key
                    }
                    prepared != null -> {
                        if (prepared.isWeighted != product.isWeighted)
                            return@commitArchiveMutation "Единица измерения товара изменилась"
                        lenta.savePrepared(prepared)
                        "lenta:${prepared.id}"
                    }
                    else -> return@commitArchiveMutation "Артикул не найден"
                }
                if (!contextMatches() || !repository.saveNormalizationEvidence(product,
                        com.mok.buylist.data.normalizationEvidence(product, chain, scope, match, "confirmed", target)))
                    return@commitArchiveMutation "Карточка или магазин изменились"
                null
            }
            if (result != null) return@withLock result
            app.cloud.signal()
            if (magnit != null && magnit.image.isNotBlank()) previewId?.let { id ->
                try { CustomProductPreviews.setFromMagnit(app, id, magnit.image, workspaceNamespace) }
                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { /* Evidence and card were already committed. */ }
            }
            null
        }
    }

    // Cloud workspaces share a durable account queue; the guest stays isolated.
    // A pending attempt is persisted before any provider request.
    init {
        viewModelScope.launch {
            val queue = repository.normalizationQueue(workspaceNamespace)
            while (true) {
                try {
                    queue.importLegacy()
                    val account = app.lentaAddressSettings.current.value.account
                    if (account == workspace?.userId && (workspace == null || workspace.job.isActive) &&
                        batchPriceRefresh.value?.running != true) {
                        val address = lenta.address.value
                        val outlet = app.catalogSearchSettings.forAccount(account).value.magnitStoreCode
                        val pending = repository.pendingReceiptNormalization().mapNotNull { (product, chain) ->
                            val scope = if (chain == "lenta") address else outlet
                            if (scope.isBlank()) null else Triple(product,
                                com.mok.buylist.data.receiptNormalizationKey(product, chain, scope), chain to scope)
                        }
                        val now = System.currentTimeMillis()
                        val uid = workspace?.userId
                        fun candidateScope(target: Pair<String, String>) =
                            com.mok.buylist.data.receiptNormalizationScopeKey(target.first, target.second)
                        val claimed = if (uid != null) {
                            app.cloud.claimCatalogNormalization(uid, pending.map { (_, key, target) ->
                                com.mok.buylist.data.NormalizationCandidate(key, candidateScope(target))
                            }, now)
                        } else {
                            queue.prune(now)
                            pending.firstOrNull { (_, key, target) -> queue.begin(key, now, candidateScope(target)) }?.second
                        }
                        val candidate = pending.firstOrNull { it.second == claimed }
                        if (candidate != null && (workspace == null || workspace.job.isActive)) {
                            val (product, key, target) = candidate
                            val result = syncReceiptProviderProduct(product, target)
                            if (result == null) {
                                if (uid != null) app.cloud.completeCatalogNormalization(uid, key, System.currentTimeMillis())
                                else queue.markCompleted(key, System.currentTimeMillis())
                            }
                        }
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // The next pass uses persisted retry state; no tight retry loop.
                }
                delay(30_000L)
            }
        }
    }

    fun refreshAllPrices() {
        if (batchPriceRefresh.value?.running == true || magnitPriceRefresh.value?.second == "Загрузка") return
        val ids = lenta.products.value.map { it.id }
        val magnit = customProducts.value.filter { !it.deleted &&
            com.mok.buylist.data.magnitArticleForProduct(com.mok.buylist.data.customKey(it.id), catalogRedirects.value) != null }
        val receiptCards = customProducts.value.filter {
            val key = com.mok.buylist.data.customKey(it.id)
            key !in catalogRedirects.value && key !in catalogRedirects.value.values &&
                com.mok.buylist.data.receiptProviderChain(it, storeProducts.value, stores.value, customBarcodes.value) != null
        }
        val mergedMagnit = lenta.products.value.filter {
            com.mok.buylist.data.magnitArticleForProduct("lenta:${it.id}", catalogRedirects.value) != null
        }
        val total = ids.size + magnit.size + mergedMagnit.size + receiptCards.size
        if (total == 0) return
        val address = lenta.address.value
        batchPriceRefresh.value = BatchPriceRefresh(0, total, 0, true)
        viewModelScope.launch {
            var failed = 0
            var completed = 0
            var missingBarcodes = 0
            var missingPrices = 0
            var addressChanged = false
            for (id in ids) {
                if (batchPriceRefresh.value?.stopping == true) break
                if (lenta.address.value != address) { addressChanged = true; break }
                try {
                    check(address.isNotBlank())
                    val result = lenta.refreshProduct(id)
                    if (!result.manualPrice && result.priceAvailable) repository.refreshSharedListPrices(id)
                    app.cloud.signal()
                    if (!result.hasBarcode) missingBarcodes++
                    if (!result.manualPrice && !result.priceAvailable) missingPrices++
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) { failed++ }
                completed++
                batchPriceRefresh.value = BatchPriceRefresh(completed, total, failed, true,
                    missingBarcodes, missingPrices, stopping = batchPriceRefresh.value?.stopping == true)
            }
            if (!addressChanged) for (product in magnit) {
                if (batchPriceRefresh.value?.stopping == true) break
                try {
                    if (updateMagnitOffer(product) != null) failed++
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { failed++ }
                completed++
                batchPriceRefresh.value = BatchPriceRefresh(completed, total, failed, true,
                    missingBarcodes, missingPrices, stopping = batchPriceRefresh.value?.stopping == true)
            }
            if (!addressChanged) for (product in mergedMagnit) {
                if (batchPriceRefresh.value?.stopping == true) break
                try {
                    if (updateMagnitOffer("lenta:${product.id}", product.name) != null) failed++
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { failed++ }
                completed++
                batchPriceRefresh.value = BatchPriceRefresh(completed, total, failed, true,
                    missingBarcodes, missingPrices, stopping = batchPriceRefresh.value?.stopping == true)
            }
            if (!addressChanged) for (product in receiptCards) {
                if (batchPriceRefresh.value?.stopping == true) break
                if (lenta.address.value != address) { addressChanged = true; break }
                try {
                    if (syncReceiptProviderProduct(product) != null) failed++
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { failed++ }
                completed++
                batchPriceRefresh.value = BatchPriceRefresh(completed, total, failed, true,
                    missingBarcodes, missingPrices, stopping = batchPriceRefresh.value?.stopping == true)
            }
            val stopped = completed < total && (addressChanged || batchPriceRefresh.value?.stopping == true)
            batchPriceRefresh.value = BatchPriceRefresh(completed, total, failed, false,
                missingBarcodes, missingPrices, stopped = stopped, addressChanged = addressChanged)
        }
    }

    /** Заканчиваем уже начатый запрос и не запускаем следующий. Сохранённые данные не откатываются. */
    fun stopBatchRefresh() {
        val current = batchPriceRefresh.value ?: return
        if (current.running && !current.stopping) batchPriceRefresh.value = current.copy(stopping = true)
    }

    fun refreshPrice(id: Long) {
        if (priceRefresh.value?.second == "Загрузка") return
        priceRefresh.value = id to "Загрузка"
        viewModelScope.launch {
            priceRefresh.value = try {
                val result = lenta.refreshProduct(id)
                if (!result.manualPrice && result.priceAvailable) repository.refreshSharedListPrices(id)
                app.cloud.signal()
                val message = buildList {
                    add("Данные товара обновлены")
                    if (!result.hasBarcode) add("штрихкод отсутствует")
                    if (result.manualPrice) add("ручная цена сохранена")
                    else if (!result.priceAvailable) add("цена недоступна")
                }.joinToString(" · ")
                id to message
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                id to (e.message ?: "Не удалось обновить товар")
            }
        }
    }

    fun saveProfile(name: String) {
        viewModelScope.launch {
            if (workspaceNamespace.isEmpty()) repository.saveProfile(name)
            else try { app.cloud.renameSelf(name) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { journal.notice("Не удалось изменить имя") }
        }
    }

    fun addProduct(product: com.mok.buylist.data.LentaProduct, onResult: (Boolean) -> Unit) {
        chooseProductStore("lenta:${product.id}", product.name, product) { storeId, price ->
            viewModelScope.launch {
                val added = ListPerformance.measure("addLenta") {
                    actionMutex.withLock {
                        val saved = lenta.savedProduct(product.id)
                        if (saved == null || (product.address == lenta.address.value && product.channel == "locc" &&
                            product.fetchedAt > saved.fetchedAt)) lenta.savePrepared(product)
                        repository.addProduct(product, plannedStoreId = storeId.orEmpty(),
                            selectedPriceKopecks = price, refreshShoppingWidget = false)
                    }
                }
                onResult(added)
                if (added) repository.actionItemByKey("lenta:${product.id}")?.let {
                    journal.record("Добавлен товар", it.name, after = it)
                }
                if (added) {
                    app.cloud.signal()
                    scheduleWidget()
                }
                if (added && (storeId.isNullOrBlank() || storeId == com.mok.buylist.data.lentaStoreId()) &&
                    lenta.address.value.isNotBlank()) {
                    val saved = lenta.savedProduct(product.id)
                    if (saved == null || saved.address != lenta.address.value ||
                        saved.channel != "locc" || com.mok.buylist.data.parsePriceKopecks(saved.price) == null ||
                        saved.isWeighted == null || saved.ean.isBlank()) {
                        try {
                            if (saved == null && product.address == lenta.address.value && product.channel == "locc")
                                lenta.save(product)
                            if (lenta.savedProduct(product.id) != null) {
                                val refreshed = lenta.refreshProduct(product.id)
                                if (!refreshed.manualPrice && refreshed.priceAvailable)
                                    repository.refreshSharedListPrices(product.id)
                            }
                            app.cloud.signal()
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: Exception) { /* Keep the item when the storefront is unavailable. */ }
                    }
                }
            }
        }
    }

    fun editCustomProduct(id: String, name: String, onResult: (String?) -> Unit) {
        viewModelScope.launch { onResult(repository.editCustomProduct(id, name)) }
    }

    fun updateCustomEstimatedPrice(id: String, priceKopecks: Long?,
        onResult: (String?) -> Unit) {
        viewModelScope.launch {
            onResult(repository.updateCustomEstimatedPrice(id, priceKopecks))
        }
    }

    fun updateCustomProductDetails(
        id: String, name: String, estimatedPriceKopecks: Long?, isWeighted: Boolean,
        onResult: (String?) -> Unit,
    ) {
        viewModelScope.launch {
            onResult(repository.updateCustomProductDetails(id, name, estimatedPriceKopecks, isWeighted))
        }
    }

    fun deleteCustomProduct(id: String, onResult: (Boolean) -> Unit) {
        viewModelScope.launch { onResult(repository.deleteCustomProduct(id)) }
    }

    fun changeCustomBarcode(id: String, previous: String?, value: String?,
        onResult: (String?) -> Unit) {
        viewModelScope.launch { onResult(repository.changeCustomBarcode(id, previous, value)) }
    }

    fun renameStore(id: String, name: String, onResult: (String?) -> Unit) {
        viewModelScope.launch { onResult(repository.renameStore(id, name)) }
    }

    fun deleteStore(id: String, onResult: (String?) -> Unit) {
        viewModelScope.launch { onResult(repository.deleteStore(id)) }
    }

    fun createCustomForStore(storeId: String, name: String, barcode: String,
        storePrice: Long?, isWeighted: Boolean, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            onResult(repository.createCustomForStore(storeId, name, barcode, storePrice, isWeighted) != null)
        }
    }

    internal fun importMagnitProduct(product: com.mok.buylist.data.MagnitProduct, addToList: Boolean,
        onResult: (com.mok.buylist.data.MagnitSavedProduct?, Boolean, String?) -> Unit) {
        viewModelScope.launch {
            val result = try {
                ListPerformance.measure("addMagnit") {
                    actionMutex.withLock {
                        val saved = repository.saveMagnitProduct(product)
                            ?: return@withLock Triple(null, false, "Не удалось сохранить товар Магнита")
                        app.cloud.signal()
                        val added = if (!addToList) true else {
                            val ok = saved.custom?.let { repository.addCustomToList(it, plannedStoreId = saved.storeId,
                                refreshShoppingWidget = false) }
                                ?: saved.lenta?.let { repository.addProduct(it, plannedStoreId = saved.storeId,
                                    refreshShoppingWidget = false) } ?: false
                            if (ok) repository.actionItemByKey(saved.key)?.let {
                                journal.record("Добавлен товар", it.name, after = it)
                            }
                            ok
                        }
                        val issue = if (added) null else if (repository.containsActiveProduct(saved.key))
                            "Товар уже в списке" else "Товар сохранён в каталог, но не добавлен в список"
                        Triple(saved, added, issue)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                android.util.Log.e("CatalogImport", "Magnit product import failed", e)
                Triple(null, false, "Ошибка сохранения товара Магнита")
            }
            onResult(result.first, result.second, result.third)
            if (addToList && result.second) {
                app.cloud.signal()
                scheduleWidget()
            }
            val custom = result.first?.custom
            if (custom != null && product.image.isNotBlank()) {
                CustomProductPreviews.setFromMagnit(app, custom.id, product.image, workspaceNamespace)
            }
        }
    }

    fun saveStoreProduct(storeId: String, productKey: String, price: Long?,
        onResult: (String?) -> Unit) {
        viewModelScope.launch {
            val issue = repository.saveStoreProduct(storeId, productKey, price)
            if (issue == null) {
                val name = if (productKey.startsWith("lenta:")) lenta.products.value.firstOrNull { "lenta:${it.id}" == productKey }?.name
                    else customProducts.value.firstOrNull { "custom:${it.id}" == productKey }?.name
                journal.record(if (price == null) "Цена магазина сброшена" else "Цена магазина сохранена", name.orEmpty())
            }
            onResult(issue)
        }
    }

    fun removeStoreProduct(storeId: String, productKey: String,
        onResult: (String?) -> Unit) {
        viewModelScope.launch { onResult(repository.removeStoreProduct(storeId, productKey)) }
    }

    fun createStore(name: String, onResult: (ShoppingStore?) -> Unit) {
        viewModelScope.launch { onResult(repository.createStore(name)) }
    }

    fun latestStorePrice(productKey: String, storeId: String,
        excludedEventId: String? = null, onResult: (Long?) -> Unit) {
        viewModelScope.launch {
            val known = try { repository.latestStorePrice(productKey, storeId, excludedEventId) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { null }
            onResult(known)
        }
    }

    fun amendPurchase(eventId: String, unitPrice: Long?, storeName: String,
        quantity: Int? = null, weightGrams: Int? = null, onResult: (String?) -> Unit) {
        viewModelScope.launch { onResult(repository.amendPurchase(eventId, unitPrice, storeName, quantity, weightGrams)) }
    }

    fun addManualProduct(name: String, barcode: String, estimatedPriceKopecks: Long?, isWeighted: Boolean,
        onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val added = ListPerformance.measure("addManual") {
                actionMutex.withLock {
                    val existing = repository.getItems().mapTo(hashSetOf()) { it.id }
                    val success = repository.addManualProduct(name, barcode, estimatedPriceKopecks, isWeighted,
                        refreshShoppingWidget = false)
                    if (success) {
                        repository.getItems().singleOrNull { it.id !in existing }?.let {
                            journal.record("Создан товар", name, after = it)
                        }
                    }
                    success
                }
            }
            onResult(added)
            if (added) {
                app.cloud.signal()
                scheduleWidget()
            }
        }
    }

    private fun chooseProductStore(key: String, name: String, external: com.mok.buylist.data.LentaProduct? = null,
        add: (String?, Long?) -> Unit) {
        viewModelScope.launch {
            val address = lenta.address.value
            val outlet = app.catalogSearchSettings.forAccount(workspace?.userId).value.magnitStoreCode
            val prices = ListPerformance.measure("chooseStore") {
                kotlinx.coroutines.withContext(Dispatchers.Default) {
                    val ready = shoppingPrices.value
                    val known = external == null || lenta.products.value.any { it == external }
                    if (ready != null && ready.address == address && known && key in ready.aliases)
                        return@withContext ready.prices(key, null)
                        .filter { price -> price.storeId == com.mok.buylist.data.lentaStoreId() ||
                            stores.value.any { it.id == price.storeId && !it.deleted } }
                    val catalog = (listOfNotNull(external) + lenta.products.value)
                        .groupBy { it.id }.values.map { rows -> rows.maxBy { it.fetchedAt } }
                    val custom = customProducts.value
                    val links = storeProducts.value
                    val shops = stores.value
                    val cached = catalogIdentityInputs.replayCache.lastOrNull()?.second
                    val aliases = if (cached != null && key in cached) cached else
                        com.mok.buylist.data.receiptAwareCatalogIdentities(catalog, custom,
                            lenta.barcodeRows.value, customBarcodes.value, catalogRedirects.value, links, shops)
                    productShopPrices(key, shops, links, expensePurchases(archive.value, bought.value),
                        aliases, catalog, address, magnitOffers.value, custom)
                        .filter { price -> price.storeId == com.mok.buylist.data.lentaStoreId() ||
                            shops.any { it.id == price.storeId && !it.deleted } }
                }
            }
            val select: (String?) -> Unit = { storeId ->
                val sameContext = address == lenta.address.value &&
                    outlet == app.catalogSearchSettings.forAccount(workspace?.userId).value.magnitStoreCode
                add(storeId, prices.firstOrNull { it.storeId == storeId }?.priceKopecks?.takeIf { sameContext })
            }
            if (prices.size > 1) customStoreRequest.value = ProductStoreRequest(name, prices, select)
            else select(prices.singleOrNull()?.storeId)
        }
    }

    fun addCustomProduct(product: CustomProduct, onResult: (Boolean) -> Unit) {
        chooseProductStore("custom:${product.id}", product.name) { storeId, price ->
            addCustomWithStore(product, storeId, price, onResult)
        }
    }

    internal fun confirmCustomStore(storeId: String?) {
        val request = customStoreRequest.value ?: return
        customStoreRequest.value = null
        request.add(storeId)
    }

    internal fun cancelCustomStore() { customStoreRequest.value = null }

    private fun addCustomWithStore(product: CustomProduct, storeId: String?, price: Long?, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val added = ListPerformance.measure("addCustom") {
                actionMutex.withLock {
                    repository.addCustomToList(product, plannedStoreId = storeId.orEmpty(),
                        selectedPriceKopecks = price, priceResolved = true,
                        refreshShoppingWidget = false)
                }
            }
            onResult(added)
            if (added) repository.actionItemByKey("custom:${product.id}")?.let {
                journal.record("Добавлен товар", it.name, after = it)
            }
            if (!added) return@launch
            app.cloud.signal()
            scheduleWidget()
            val receiptChain = repository.receiptProviderChainForProduct(product)
            if (receiptChain != null) {
                try { syncReceiptProviderProduct(product) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { /* Offline: preserve the original receipt card and list. */ }
            } else if (storeId != null && stores.value.any { it.id == storeId && !it.deleted &&
                    it.nameKey == nameKeyOf("Магнит") }) {
                val key = com.mok.buylist.data.customKey(product.id)
                val redirects = catalogRedirects.value
                val canonical = redirects[key] ?: key
                if (com.mok.buylist.data.magnitArticleForProduct(canonical, redirects) != null &&
                    magnitOffers.value.none { (redirects[it.productKey] ?: it.productKey) == canonical }) {
                    try {
                        updateMagnitOffer(product)
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { /* Keep the item when the storefront is unavailable. */ }
                }
            }
        }
    }

    fun buyScannedCustom(product: CustomProduct, price: Long?, storeName: String, weightGrams: Int?,
        onResult: (Boolean) -> Unit) {
        viewModelScope.launch { actionMutex.withLock {
            val before = repository.getItems().associateBy { it.id }
            val result = repository.buyScannedCustom(product, price, storeName, weightGrams)
            if (result == null) { onResult(false); return@withLock }
            repository.actionItem(result.item.id)?.let { after ->
                journal.record("Покупка отмечена", after.name, before = before[after.id], after = after)
            }
            onResult(true)
        } }
    }

    fun buyScanned(product: com.mok.buylist.data.LentaProduct, price: Long?, weightGrams: Int? = null, storeName: String? = null, onResult: (Boolean) -> Unit) {
        viewModelScope.launch { actionMutex.withLock {
            val before = repository.getItems().associateBy { it.id }
            val result = repository.buyScanned(product, price, weightGrams, storeName)
            if (result == null) { onResult(false); return@withLock }
            repository.actionItem(result.item.id)?.let { after ->
                journal.record("Покупка отмечена", after.name, before = before[after.id], after = after)
            }
            onResult(true)
        } }
    }

    fun buy(item: ShoppingItem, priceOverride: Long? = null, storeName: String? = null, weightGrams: Int? = null) {
        viewModelScope.launch { actionMutex.withLock {
            val before = repository.actionItem(item.id)?.takeUnless { it.deleted } ?: return@withLock
            val changed = ListPerformance.measure("buy") { repository.buy(item.id, priceOverride, storeName = storeName, weightGrams = weightGrams) }
            if (!changed) {
                journal.notice("Не удалось отметить покупку. Проверьте магазин и количество.")
                return@withLock
            }
            val after = repository.actionItem(item.id)
            if (after?.deleted == true) journal.record("Покупка отмечена", before.name, before, after)
        } }
    }

    fun setQuantity(item: ShoppingItem, quantity: Int) {
        viewModelScope.launch { actionMutex.withLock {
            val before = repository.actionItem(item.id)?.takeUnless { it.deleted } ?: return@withLock
            ListPerformance.measure("quantity") { repository.setQuantity(item.id, quantity, refreshShoppingWidget = false) }
            scheduleWidget()
            val after = repository.actionItem(item.id)
            if (after != null && after.quantity != before.quantity)
                journal.record("Количество изменено", "${before.name} · ${before.quantity} → ${after.quantity}", before, after)
        } }
    }

    fun setWeight(item: ShoppingItem, grams: Int?) {
        viewModelScope.launch { actionMutex.withLock {
            val before = repository.actionItem(item.id)?.takeUnless { it.deleted } ?: return@withLock
            repository.setWeight(item.id, grams)
            val after = repository.actionItem(item.id)
            if (after != null && after != before) journal.record("Вес изменён", before.name, before, after)
        } }
    }

    fun clearList() {
        viewModelScope.launch { actionMutex.withLock {
            if (repository.clearList() > 0) {
                journal.record("Список очищен")
                app.cloud.signal()
            }
        } }
    }

    fun finishTrip() {
        viewModelScope.launch { actionMutex.withLock {
            if (bought.value.isNotEmpty()) {
                ListPerformance.measure("finish") { repository.finishTrip() }
                journal.record("Список завершён")
            }
        } }
    }

    internal fun replacePlannedProduct(item: ShoppingItem, key: String, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            val issue = actionMutex.withLock { repository.replacePlannedProduct(item, key) }
            if (issue == null) app.cloud.signal()
            onResult(issue)
        }
    }

    fun remove(item: ShoppingItem) {
        viewModelScope.launch { actionMutex.withLock {
            val (before, at) = repository.remove(item.id) ?: return@withLock
            journal.record("Товар удалён", before.name, before = before, removedAt = at)
        } }
    }

    fun restore(item: ShoppingItem) {
        undoableRecentActions(actions.value).firstOrNull { it.before?.id == item.id || it.after?.id == item.id }
            ?.let { undoAction(it.id) }
    }

    internal fun dismissNotification(id: String) {
        viewModelScope.launch { actionMutex.withLock {
            val action = actions.value.firstOrNull { it.id == id } ?: return@withLock
            if (action.canUndo && repository.canUndoListAction(action.before, action.after, action.removedAt)) return@withLock
            journal.clear(setOf(id))
            accountJournal?.clear(setOf(id))
        } }
    }

    internal fun clearNotifications(group: NotificationGroup?) {
        viewModelScope.launch { actionMutex.withLock {
            val snapshot = actions.value
            // Проверяем фактическое состояние БД, а не потенциально устаревший UI StateFlow.
            val protectedIds = undoableRecentActions(snapshot).filter { action ->
                repository.canUndoListAction(action.before, action.after, action.removedAt)
            }.mapTo(HashSet()) { it.id }
            val ids = notificationIdsToClear(snapshot, group, protectedIds)
            journal.clear(ids)
            accountJournal?.clear(ids)
        } }
    }

    /** Explicitly confirmed full cleanup; also forfeits the remaining undo history. */
    internal fun clearAllNotifications() {
        viewModelScope.launch { actionMutex.withLock {
            val ids = actions.value.mapTo(HashSet()) { it.id }
            journal.clear(ids)
            accountJournal?.clear(ids)
        } }
    }

    internal fun undoAction(id: String) {
        viewModelScope.launch { actionMutex.withLock {
            val action = undoableRecentActions(actions.value).firstOrNull { it.id == id } ?: return@withLock
            val success = repository.undoListAction(action.before, action.after, action.removedAt)
            val restored = if (success) action.before?.let { repository.actionItem(it.id) } else null
            journal.completeUndo(id, success, restored)
        } }
    }

    internal suspend fun hasReceiptApiToken(): Boolean =
        if (com.mok.buylist.BuildConfig.UI_CAPTURE &&
            com.mok.buylist.BuildConfig.APPLICATION_ID.endsWith(".capture") &&
            com.mok.buylist.BuildConfig.SUPABASE_URL == "http://10.0.2.2:54321" &&
            app.filesDir.resolve("capture-receipt-api.enabled").isFile) true
        else app.cloud.receiptApiConfigured()

    internal suspend fun fetchReceipt(qr: com.mok.buylist.data.FiscalQr): com.mok.buylist.data.ReceiptDocument =
        if (com.mok.buylist.BuildConfig.UI_CAPTURE &&
            com.mok.buylist.BuildConfig.APPLICATION_ID.endsWith(".capture") &&
            com.mok.buylist.BuildConfig.SUPABASE_URL == "http://10.0.2.2:54321" &&
            app.filesDir.resolve("capture-receipt-api.enabled").isFile) {
            // Asset exists only in uiCapture. Exercise the normal parser and QR
            // validation; never fall back to a live fiscal API in fixture mode.
            com.mok.buylist.data.parseReceiptApiResponse(
                app.assets.open("capture-receipt.json").bufferedReader().use { it.readText() }, qr)
        } else app.cloud.fetchSharedReceipt(qr)

    internal suspend fun receiptStoreAlias(seller: String): String? = app.cloud.receiptStoreAlias(seller)
    internal suspend fun rememberReceiptStoreAlias(seller: String, store: com.mok.buylist.data.ShoppingStore): String? =
        if (store.deleted || stores.value.none { it.id == store.id && !it.deleted }) "Магазин не найден"
        else app.cloud.rememberReceiptStoreAlias(seller, store.id)

    private suspend fun searchReceiptStoreCatalog(query: String, useLenta: Boolean, useMagnit: Boolean,
        address: String, magnitStoreCode: String, isCurrent: () -> Boolean = { true }): List<com.mok.buylist.data.ReceiptCatalogOption>? {
        return try {
                kotlinx.coroutines.withTimeoutOrNull(45_000L) {
                    val options = com.mok.buylist.data.CatalogCandidateAccumulator()
                    if (!isCurrent()) return@withTimeoutOrNull null
                    if (useLenta && address.isNotBlank()) {
                        var page = 1
                        while (true) {
                            if (!isCurrent() || page > 30) return@withTimeoutOrNull null
                            val response = lenta.search(query, address, page++)
                            if (!isCurrent()) return@withTimeoutOrNull null
                            if (response.isEmpty()) break
                            val previous = options.size
                            response.forEach { product ->
                                val key = "lenta:${product.id}"
                                options.add(com.mok.buylist.data.ReceiptCatalogOption(key, product.name,
                                    product.isWeighted, com.mok.buylist.data.parsePriceKopecks(product.price),
                                    setOf(product.ean).filter { com.mok.buylist.data.validProductBarcode(it) }.toSet(),
                                    official = true, pack = product.pack, lenta = product))
                            }
                            if (options.size == previous) return@withTimeoutOrNull null
                        }
                    } else if (useMagnit && magnitStoreCode.isNotBlank()) {
                        var offset = 0
                        var pages = 0
                        while (true) {
                            if (!isCurrent() || pages++ >= 30) return@withTimeoutOrNull null
                            val response = app.magnitCatalog.search(query, offset, magnitStoreCode)
                            if (!isCurrent()) return@withTimeoutOrNull null
                            val previous = options.size
                            response.products.forEach { product ->
                                val originalKey = "custom:" + product.catalogId
                                val key = catalogRedirects.value[originalKey] ?: originalKey
                                options.add(com.mok.buylist.data.ReceiptCatalogOption(key, product.name,
                                    product.isWeighted, product.priceKopecks, official = true, magnit = product))
                            }
                            if (!response.hasMore) break
                            if (options.size == previous) return@withTimeoutOrNull null
                            offset += com.mok.buylist.data.MAGNIT_PAGE_SIZE
                        }
                    } else return@withTimeoutOrNull null
                    options.options()
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { null }
    }

    internal suspend fun prepareReceiptCatalog(receipt: com.mok.buylist.data.ReceiptDocument, store: String,
        units: Map<Int, Int>): com.mok.buylist.data.ReceiptCatalogPlan {
        val lines = com.mok.buylist.data.resolvedReceiptImportLines(receipt, units)
        val address = lenta.address.value
        val selection = app.lentaAddressSettings.current.value.account
        val settings = app.catalogSearchSettings.forAccount(selection).value
        val local = repository.receiptCatalogOptions(store, address)
        val storeKey = nameKeyOf(store)
        // Receipt identity must be checked against its own chain even when
        // the optional storefront search is hidden in the add-product screen.
        val useLenta = storeKey == nameKeyOf("Лента")
        val useMagnit = storeKey == nameKeyOf("Магнит")
        val provider: (suspend (String) -> List<com.mok.buylist.data.ReceiptCatalogOption>?)? =
            if (useLenta || useMagnit) { query ->
                searchReceiptStoreCatalog(query, useLenta, useMagnit, address, settings.magnitStoreCode) {
                    lenta.address.value == address && app.lentaAddressSettings.current.value.account == selection &&
                        app.catalogSearchSettings.forAccount(selection).value.magnitStoreCode == settings.magnitStoreCode &&
                        (workspace == null || workspace.job.isActive)
                }
            } else null
        val resolver = com.mok.buylist.data.CatalogResolver(local, provider, searchBarcode = useLenta)
        val result = lines.map { resolver.resolve(it) }
        check(lenta.address.value == address && app.lentaAddressSettings.current.value.account == selection &&
            app.catalogSearchSettings.forAccount(selection).value.magnitStoreCode == settings.magnitStoreCode) {
            "Магазин изменился. Повторите поиск."
        }
        return com.mok.buylist.data.ReceiptCatalogPlan(receipt.key, store, units.toMap(), result, address, settings.magnitStoreCode, selection)
    }

    internal suspend fun createArchiveFromReceipt(receipt: com.mok.buylist.data.ReceiptDocument, store: String,
        units: Map<Int, Int>, plan: com.mok.buylist.data.ReceiptCatalogPlan,
        selections: Map<Int, String>): com.mok.buylist.data.ReceiptArchiveResult {
        fun validatePlan() {
            check(plan.receiptKey == receipt.key && plan.store == store && plan.units == units &&
                plan.lines.size == selections.size && plan.account == app.lentaAddressSettings.current.value.account &&
                plan.lentaAddress == lenta.address.value &&
                plan.magnitOutlet == app.catalogSearchSettings.forAccount(plan.account).value.magnitStoreCode) {
                "Проверьте сопоставление товаров повторно: магазин или чек изменился"
            }
        }
        validatePlan()
        // Validate every selection before making any network request or catalog write.
        val selected = plan.lines.mapIndexed { index, match ->
            val choice = selections[index] ?: error("Выберите товар для позиции " + (index + 1))
            if (choice == com.mok.buylist.data.RECEIPT_NEW_PRODUCT) {
                check(match.allowCreate) { "Для позиции уже найден товар в каталоге" }
                null
            } else match.options.firstOrNull { it.key == choice } ?: error("Выбранный товар недоступен")
        }
        val preparedLenta = selected.mapNotNull { it?.lenta }.distinctBy { it.id }.associate { product ->
            check(product.address == plan.lentaAddress) { "Адрес Ленты изменился" }
            product.id to lenta.prepareForSave(product)
        }
        val previews = linkedMapOf<String, String>()
        val result = actionMutex.withLock {
            validatePlan()
            repository.createArchiveFromReceipt(receipt, store, units, persistSelectedProducts = {
                validatePlan()
                val resolved = linkedMapOf<Int, String>()
                selected.forEachIndexed { index, option ->
                    val magnit = option?.magnit
                    val lentaProduct = option?.lenta
                    if (magnit != null) {
                        val saved = repository.saveMagnitProduct(magnit) ?: error("Не удалось сохранить товар Магнита")
                        resolved[index] = saved.key
                        saved.custom?.let { custom ->
                            if (magnit.image.isNotBlank()) previews[custom.id] = magnit.image
                        }
                    } else if (lentaProduct != null) {
                        lenta.savePrepared(preparedLenta.getValue(lentaProduct.id))
                        resolved[index] = checkNotNull(option).key
                    } else {
                        resolved[index] = option?.productUuid?.let { "uuid:$it" }
                            ?: option?.key ?: com.mok.buylist.data.RECEIPT_NEW_PRODUCT
                    }
                }
                validatePlan()
                resolved
            }).also { app.cloud.signal() }
        }
        // Preview files are not transactional. Never write them before the receipt commits.
        for ((id, image) in previews) {
            try {
                CustomProductPreviews.setFromMagnit(app, id, image, workspaceNamespace)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A failed preview must not turn a committed receipt into a failed import.
            }
        }
        return result
    }
    internal suspend fun replaceArchiveBuyer(archives: List<ArchivedList>, sourceId: String, targetId: String): String? =
        actionMutex.withLock {
            repository.replaceArchiveBuyer(archives, sourceId, targetId).also { if (it == null) app.cloud.signal() }
        }

    internal suspend fun editArchivePurchase(list: ArchivedList, eventId: String?, name: String, barcode: String, store: String, price: Long?, quantity: Int, grams: Int?, product: com.mok.buylist.data.LentaProduct? = null, customId: String? = null): String? {
        val prepared = product?.takeIf { eventId == null }?.let { lenta.prepareForSave(it) }
        return actionMutex.withLock {
            repository.commitArchiveMutation {
                if (prepared != null) {
                    if (prepared.address.isNotBlank() && prepared.address != lenta.address.value) return@commitArchiveMutation "Адрес Ленты изменился"
                    lenta.savePrepared(prepared)
                }
                repository.editArchivePurchase(list, eventId, name, barcode, store, price, quantity, grams, product?.id, customId)
            }.also { if (it == null) app.cloud.signal() }
        }
    }
    internal suspend fun addArchiveBarcode(eventId: String, code: String, list: ArchivedList): String? = actionMutex.withLock {
        val event = list.events.mapNotNull(::decodePurchaseEvent).firstOrNull { it.id == eventId } ?: return@withLock "Покупка не найдена"
        val error = if (event.customProductId.isNotBlank()) repository.changeCustomBarcode(event.customProductId, null, code)
            else event.productId?.let { lenta.addBarcode(it, code) } ?: "Товар не привязан к каталогу"
        if (error == null) app.cloud.signal()
        error
    }
    internal val archiveReceipts = repository.observeReceipts()
    internal val archiveReceiptLinks = repository.observeReceiptLinks()
    internal suspend fun prepareReceipts() = repository.prepareReceipts()
    internal suspend fun attachReceipt(uid: String, receipt: com.mok.buylist.data.ReceiptDocument, store: String) =
        actionMutex.withLock { repository.attachReceipt(uid, receipt, store).also { if (it == null) app.cloud.signal() } }
    internal suspend fun saveReceiptLink(uid: String, receipt: com.mok.buylist.data.ReceiptDocument, index: Int, key: String) =
        actionMutex.withLock { repository.saveReceiptLink(uid, receipt, index, key).also { if (it) app.cloud.signal() } }
    internal suspend fun addReceiptPurchase(uid: String, receipt: com.mok.buylist.data.ReceiptDocument, index: Int, product: com.mok.buylist.data.LentaProduct?, customId: String?, name: String?, barcode: String, weighted: Boolean): String? {
        val prepared = product?.let { lenta.prepareForSave(it) }
        return actionMutex.withLock {
            repository.commitArchiveMutation {
                if (prepared != null) {
                    if (prepared.address.isNotBlank() && prepared.address != lenta.address.value) return@commitArchiveMutation "Адрес Ленты изменился"
                    lenta.savePrepared(prepared)
                }
                repository.addReceiptPurchase(uid, receipt, index, product?.id, customId, name, barcode, weighted)
            }.also { if (it == null) app.cloud.signal() }
        }
    }
    internal suspend fun removeReceiptExtra(list: ArchivedList, ids: Set<String>) = actionMutex.withLock {
        repository.removeReceiptExtra(list, ids).also { if (it == null) app.cloud.signal() }
    }
    internal suspend fun splitReceiptPurchase(list: ArchivedList, receipt: com.mok.buylist.data.ReceiptDocument, index: Int, eventId: String) =
        actionMutex.withLock { repository.splitReceiptPurchase(list, receipt, index, eventId).also { if (it == null) app.cloud.signal() } }
    internal suspend fun detachReceipt(uid: String, key: String) = actionMutex.withLock { repository.detachReceipt(uid, key).also { if (it) app.cloud.signal() } }
    internal suspend fun applyReceiptCorrections(list: ArchivedList, changes: List<com.mok.buylist.data.ReceiptChange>, receipt: com.mok.buylist.data.ReceiptDocument, confirmed: Map<Int, String>) =
        actionMutex.withLock { repository.applyReceiptCorrections(list, changes, receipt, confirmed).also { if (it == null) app.cloud.signal() } }

    fun deleteArchived(list: ArchivedList) {
        viewModelScope.launch { repository.deleteArchived(list.id) }
    }

    /** Возвращает в текущий список выбранные товары из архивного; те, что уже в списке, пропускаются. */
    fun repeatArchived(
        names: List<String>, quantities: List<Int>, events: List<String>,
        onDone: (com.mok.buylist.data.RepeatItemsResult) -> Unit,
    ) {
        viewModelScope.launch {
            val result = ListPerformance.measure("repeatArchive") {
                actionMutex.withLock {
                    repository.repeatItems(names, quantities, events, refreshShoppingWidget = false)
                }
            }
            onDone(result)
            if (result.added > 0) {
                app.cloud.signal()
                scheduleWidget()
            }
        }
    }
}
