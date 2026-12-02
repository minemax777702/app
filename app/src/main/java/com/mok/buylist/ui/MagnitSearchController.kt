package com.mok.buylist.ui

import com.mok.buylist.data.MagnitProduct
import com.mok.buylist.data.MagnitSearchPage
import com.mok.buylist.data.MAGNIT_PAGE_SIZE
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

internal data class MagnitSearchState(
    val query: String = "",
    val products: List<MagnitProduct> = emptyList(),
    val loading: Boolean = false,
    val pending: Boolean = false,
    val failed: Boolean = false,
    val started: Boolean = false,
    val complete: Boolean = false,
    val paused: Boolean = false,
    val hasMore: Boolean = false,
)

internal class MagnitSearchController(
    private val search: suspend (String, Int) -> MagnitSearchPage,
    private val scope: CoroutineScope,
) {
    val state = MutableStateFlow(MagnitSearchState())
    private var job: Job? = null
    private var query = ""
    private var enabled = false
    private var localFound = false
    private var fullSearch = false
    private var offset = 0

    fun update(raw: String, enabled: Boolean, localFound: Boolean, fullSearch: Boolean) {
        val text = raw.trim()
        if (query == text && this.enabled == enabled && this.localFound == localFound && this.fullSearch == fullSearch) return
        job?.cancel()
        query = text
        this.enabled = enabled
        this.localFound = localFound
        this.fullSearch = fullSearch
        offset = 0
        state.value = MagnitSearchState(query = text, complete = !enabled || text.length < 2)
        if (enabled && text.length >= 2 && (!localFound || fullSearch)) {
            state.value = state.value.copy(pending = true)
            job = scope.launch { delay(500); fetch() }
        }
    }

    fun searchOnline() {
        if (!enabled || query.length < 2 || state.value.loading || state.value.complete) return
        job?.cancel()
        state.value = state.value.copy(pending = false, loading = true, paused = false, failed = false)
        job = scope.launch { fetch() }
    }

    fun stop() {
        if (!state.value.loading && !state.value.pending) return
        job?.cancel()
        state.value = state.value.copy(loading = false, pending = false, paused = true, hasMore = true)
    }

    private suspend fun fetch() {
        state.value = state.value.copy(loading = true, pending = false, failed = false, started = true, paused = false)
        try {
            var pages = 0
            do {
                val page = withTimeout(30_000) { search(query, offset) }
                currentCoroutineContext().ensureActive()
                val current = state.value
                val combined = (current.products + page.products).distinctBy { it.externalId }
                val stalled = page.hasMore && combined.size == current.products.size
                offset += MAGNIT_PAGE_SIZE
                state.value = current.copy(products = combined, complete = !page.hasMore,
                    hasMore = page.hasMore, paused = stalled)
                pages++
                if (stalled || !page.hasMore || !fullSearch) break
                delay(120)
            } while (pages < 30)
            state.value = state.value.copy(loading = false,
                paused = state.value.paused || (fullSearch && state.value.hasMore && pages >= 30))
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            state.value = state.value.copy(loading = false, failed = true, hasMore = true)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            state.value = state.value.copy(loading = false, failed = true, hasMore = true)
        }
    }
}
