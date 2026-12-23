package com.mok.buylist.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mok.buylist.data.*
import com.mok.buylist.ShoppingApp
import com.mok.buylist.repository
import com.mok.buylist.R
import com.mok.buylist.data.nameKeyOf
import com.mok.buylist.lentaCatalog
import com.mok.buylist.ui.theme.LocalPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

@Composable
fun LentaSettings(onDismiss: () -> Unit) {
    CatalogSearchSettingsSheet(onDismiss)
}

/** The same result list and sorting controls for local, Lenta and Magnit sources. */
@Composable
internal fun LentaSuggestions(query: String, modifier: Modifier = Modifier,
    onAdd: (LentaProduct) -> Unit, onSettings: () -> Unit,
    onlineOnly: Boolean = false, hasOtherResults: Boolean = false,
    leadingResults: LazyListScope.() -> Unit = {}, footer: (@Composable () -> Unit)? = null,
    customResults: List<ProductSearchRow> = emptyList(),
    preferLocal: Boolean = false,
    emptyFooter: (@Composable () -> Unit)? = null,
    session: CatalogSearchSession? = null,
    onMagnit: ((MagnitProduct) -> Unit)? = null,
    autoSearchStores: Boolean = false,
    groupByOrigin: Boolean = false,
    customContent: @Composable (ProductSearchRow, String) -> Unit = { _, _ -> }) {
    val context = LocalContext.current
    val app = context.applicationContext as ShoppingApp
    val catalog = context.lentaCatalog
    val address by catalog.address.collectAsStateWithLifecycle()
    val lentaStoreId by catalog.storeId.collectAsStateWithLifecycle()
    val saved by catalog.products.collectAsStateWithLifecycle()
    val barcodeRows by catalog.barcodeRows.collectAsStateWithLifecycle()
    val ready by catalog.ready.collectAsStateWithLifecycle()
    val p = LocalPalette.current
    val trimmed = query.trim()
    val useLenta = session?.let { it.options.usesLenta(it.source) } ?: true
    val requestedMagnit = session?.let { it.options.usesMagnit(it.source) } == true && onMagnit != null
    val useMagnit = requestedMagnit && !isBarcodeSearch(trimmed)
    val networkAddress = if (useLenta && lentaStoreId > 0L) address else ""
    val magnitStoreCode = session?.options?.magnitStoreCode ?: MAGNIT_STORE_CODE
    val listState = key(trimmed, networkAddress, lentaStoreId, session?.source, magnitStoreCode) { rememberLazyListState() }
    val dismissKeyboard = rememberDismissKeyboard()
    val scope = rememberCoroutineScope()
    val controller = remember(catalog, scope, lentaStoreId) { LentaSearchController(catalog::search, scope, catalog::barcodeAliases) }
    DisposableEffect(controller) { onDispose { controller.stop() } }
    val magnitController = remember(app, scope, magnitStoreCode) {
        MagnitSearchController({ text, offset -> app.magnitCatalog.search(text, offset, magnitStoreCode) }, scope)
    }
    DisposableEffect(magnitController) { onDispose { magnitController.stop() } }
    val observedState by controller.state.collectAsStateWithLifecycle()
    val magnitObserved by magnitController.state.collectAsStateWithLifecycle()
    val state = if (observedState.requestQuery == trimmed && observedState.requestAddress == networkAddress) observedState
        else LentaSearchState(pending = trimmed.length >= 2 && networkAddress.isNotBlank())
    val magnit = if (useMagnit && magnitObserved.query == trimmed) magnitObserved
        else MagnitSearchState(query = trimmed, complete = !useMagnit)
    var sort by rememberSaveable { mutableStateOf(ProductSort.DEFAULT) }
    val priceIndex = if (session != null) searchPriceIndex(saved, barcodeRows, address) else null
    val localSavedMatch = remember(saved, barcodeRows, trimmed, onlineOnly) {
        val search = com.mok.buylist.data.CatalogSearchQuery(trimmed)
        !onlineOnly && trimmed.length >= 2 &&
            saved.any { search.matches(it.name, it.pack,
                if (search.needsBarcodeLookup) catalog.barcodeAliases(it.id) else emptySet()) }
    }
    val otherLocalMatches = preferLocal && customResults.isNotEmpty()
    val resultRows = remember(state.local, state.online, magnit.products, address, sort, customResults, trimmed, priceIndex, groupByOrigin) {
        val externalRows = magnit.products.map { ProductSearchRow.magnit(it) }
        val localKeys = customResults.mapTo(HashSet()) { it.key }
        val externalKeys = if (groupByOrigin) emptySet<String>() else externalRows.mapTo(HashSet()) { it.key }
        val local = customResults.filterNot { it.key in externalKeys }.map { row ->
            val custom = row.custom
            if (custom != null && magnitExternalId(custom.id) != null && priceIndex != null) {
                val price = priceIndex.prices(row.key).firstOrNull { it.storeName == MAGNIT_STORE_NAME }?.priceKopecks
                ProductSearchRow.custom(custom, price ?: row.price)
            } else row
        }
        val rows = local + (state.local + state.online).distinctBy { it.id }.map {
            ProductSearchRow.lenta(it, searchCatalogPrice(it, address))
        } + externalRows.filterNot { groupByOrigin && it.key in localKeys }
        val ranked = if (sort == ProductSort.DEFAULT) rows.sortedBy { row ->
            productSearchRank(row.lenta?.name ?: row.custom?.name ?: row.magnit?.name.orEmpty(),
                row.lenta?.pack.orEmpty(), trimmed)
        } else rows
        sortProductRows(ranked, sort)
    }
    LaunchedEffect(controller, trimmed, networkAddress, saved, barcodeRows, onlineOnly, ready, otherLocalMatches) {
        if (ready) controller.update(trimmed, networkAddress, saved, onlineOnly,
            fullSearch = sort != ProductSort.DEFAULT, otherLocalMatches = otherLocalMatches, autoSearch = autoSearchStores)
    }
    LaunchedEffect(controller, sort, ready, useLenta) {
        if (ready && useLenta) controller.setFullSearch(sort != ProductSort.DEFAULT)
    }
    LaunchedEffect(trimmed, useMagnit, magnitController, ready, onlineOnly, otherLocalMatches, localSavedMatch, sort, customResults, autoSearchStores, groupByOrigin) {
        magnitController.update(trimmed, useMagnit && ready, !onlineOnly && (otherLocalMatches || localSavedMatch),
            sort != ProductSort.DEFAULT, autoSearch = autoSearchStores,
            savedIds = if (groupByOrigin) customResults.mapNotNull { it.custom?.id }.toSet() else emptySet())
    }
    val fullSort = sort != ProductSort.DEFAULT && (networkAddress.isNotBlank() || useMagnit) && trimmed.length >= 2
    val lentaSearching = useLenta && (state.pending || state.loading)
    val magnitSearching = useMagnit && (magnit.pending || magnit.loading)
    val searching = lentaSearching || magnitSearching || (!ready && trimmed.length >= 2)
    val lentaDone = !useLenta || state.complete
    val magnitDone = !useMagnit || magnit.complete
    val failed = (useLenta && state.failed) || (useMagnit && magnit.failed)
    fun comparison(row: ProductSearchRow): String {
        if (session?.options?.comparePrices != true || priceIndex == null) return ""
        val offers = priceIndex.prices(row.key).filter { it.priceKopecks != null }
        val primary = when {
            row.lenta != null -> "Лента"
            row.magnit != null || row.custom?.let { magnitExternalId(it.id) != null } == true -> MAGNIT_STORE_NAME
            else -> null
        }
        if (offers.size < 2 && (primary == null || row.price == null || offers.none { it.storeName != primary })) return ""
        return offers.filter { it.storeName != primary }.joinToString(" · ") {
            it.storeName + ": " + formatUiMoney(it.priceKopecks!!)
        }
    }
    Column(modifier.fillMaxWidth().padding(top = 4.dp)) {
        if (trimmed.length >= 2 || hasOtherResults || footer != null || groupByOrigin) {
            if (trimmed.length >= 2 || groupByOrigin) {
                val onSort: (ProductSort) -> Unit = { selected ->
                    sort = selected
                    if (useLenta) controller.setFullSearch(selected != ProductSort.DEFAULT)
                    dismissKeyboard()
                }
                if (groupByOrigin && session != null) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        CatalogSearchSourceMenu(session, Modifier.weight(1f))
                        ProductSortMenu(sort, onSort, Modifier.weight(1f))
                    }
                } else ProductSortMenu(sort, onSort)
            }
            if (fullSort && searching) {
                Column(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Загружаем все результаты", color = p.textSecondary, fontSize = 12.sp)
                    FreshCutProgress()
                    FreshCutSecondaryButton("Остановить поиск", { controller.stop(); magnitController.stop() })
                }
            }
            val emptyResult = trimmed.length >= 2 && !hasOtherResults &&
                resultRows.isEmpty() && lentaDone && magnitDone && !searching && !failed &&
                !(requestedMagnit && !useMagnit)
            if (emptyResult) {
                FreshCutEmptyState(icon = R.drawable.ic_search, title = stringResource(R.string.empty_search_title),
                    description = stringResource(R.string.empty_search_description), modifier = Modifier.weight(1f))
                emptyFooter?.invoke()
                footer?.invoke()
            } else LazyColumn(
                Modifier.fillMaxWidth().weight(1f), state = listState, overscrollEffect = null,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (useLenta && (address.isBlank() || lentaStoreId <= 0L) && trimmed.length >= 2 && ready) item(key = "search-address") {
                    FreshCutStatusCard("Магазин не выбран", "Для поиска в Ленте выберите магазин в настройках.", "Настройки магазинов", onSettings)
                }
                if (useLenta && state.failed && !lentaSearching) item(key = "search-error") {
                    FreshCutStatusCard("Не удалось загрузить товары Ленты",
                        state.failureMessage ?: "Повторите поиск.", "Повторить", controller::searchOnline, warning = true)
                }
                if (useMagnit && magnit.failed && !magnitSearching) item(key = "magnit-error") {
                    FreshCutStatusCard("Не удалось загрузить товары Магнита",
                        "Сохранённые товары доступны. Повторите поиск позже.", "Повторить", magnitController::searchOnline, warning = true)
                }
                if (requestedMagnit && !useMagnit && trimmed.length >= 2 && resultRows.isEmpty()) item(key = "magnit-ean") {
                    Text("Магнит поддерживает поиск по названию. Штрихкод можно добавить после покупки.",
                        color = p.textSecondary, fontSize = 13.sp)
                }
                leadingResults()
                val localIds = state.local.mapTo(HashSet()) { "lenta:" + it.id }
                val localRows = resultRows.filter { it.custom != null || it.key in localIds }
                val remoteRows = resultRows.filterNot { it.custom != null || it.key in localIds }
                fun LazyListScope.renderRows(rows: List<ProductSearchRow>) { items(rows, key = { it.key }) { row ->
                    val product = row.lenta
                    val external = row.magnit
                    val alternatives = comparison(row)
                    when {
                        product != null -> LentaResult(product, row, { onAdd(product) },
                            storeLabel = "Лента", comparison = alternatives)
                        external != null -> MagnitResult(external, row, { onMagnit?.invoke(external) }, alternatives)
                        else -> customContent(row, alternatives)
                    }
                }
                }
                if (groupByOrigin) {
                    if (localRows.isNotEmpty()) {
                        item(key = "local-heading") { Text("Сохранённые товары", color = p.textSecondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                        renderRows(localRows)
                    }
                    if (remoteRows.isNotEmpty()) {
                        item(key = "remote-heading") { Text("Результаты поиска", color = p.textSecondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                        renderRows(remoteRows)
                    }
                } else if (!fullSort || !searching) renderRows(resultRows)
                if (!autoSearchStores && useLenta && !fullSort && !onlineOnly && (state.local.isNotEmpty() || otherLocalMatches) &&
                    !state.started && !lentaSearching && !state.paused && address.isNotBlank()) {
                    item { FreshCutSecondaryButton("Найти в Ленте", controller::searchOnline) }
                }
                if (!autoSearchStores && useMagnit && !onlineOnly && !fullSort && (localSavedMatch || otherLocalMatches) &&
                    !magnit.started && !magnitSearching && !magnit.paused) {
                    item { FreshCutSecondaryButton("Найти в Магните", magnitController::searchOnline) }
                }
                if (useLenta && !lentaSearching && !state.complete && !state.failed && (state.stalled || state.paused)) item(key = "search-paused") {
                    FreshCutStatusCard("Поиск Ленты приостановлен",
                        if (state.stalled) "Лента возвращает повторяющиеся страницы. Результат неполный."
                        else "Результат неполный. Можно продолжить поиск.",
                        "Продолжить поиск", controller::searchOnline)
                }
                if (useMagnit && !magnitSearching && !magnit.complete && !magnit.failed && magnit.paused) item(key = "magnit-paused") {
                    FreshCutStatusCard("Поиск Магнита приостановлен", "Результат неполный. Можно продолжить поиск.",
                        "Продолжить поиск", magnitController::searchOnline)
                }
                if (searching && !fullSort) item(key = "search-loading") {
                    FreshCutLoading(if (ready) "Ищем товары…" else "Загружаем каталог…", compact = true)
                }
                if (searching && !fullSort && ready) item(key = "search-stop") {
                    FreshCutSecondaryButton("Остановить поиск", { controller.stop(); magnitController.stop() })
                }
                if (useLenta && state.hasMore && !state.failed && !lentaSearching && !state.paused && !state.stalled) {
                    item { FreshCutSecondaryButton(if (session == null) "Показать ещё" else "Ещё в Ленте", controller::searchOnline) }
                }
                if (useMagnit && magnit.hasMore && !magnit.failed && !magnitSearching && !magnit.paused) {
                    item { FreshCutSecondaryButton("Ещё в Магните", magnitController::searchOnline) }
                }
                if (footer != null) item(key = "search-footer") { footer() }
                if (emptyFooter != null && resultRows.isEmpty() && !searching && !failed && requestedMagnit && !useMagnit && lentaDone) {
                    item(key = "search-empty-footer") { emptyFooter() }
                }
            }
        }
    }
}

/** Comparison uses only already known store links and confirmed barcode identities. */
@Composable
private fun searchPriceIndex(saved: List<LentaProduct>, barcodeRows: List<StoredProductBarcode>, address: String): ProductShopPriceIndex {
    val repository = LocalContext.current.repository
    val custom by remember(repository) { repository.observeCustomProducts() }.collectAsStateWithLifecycle(emptyList())
    val customCodes by remember(repository) { repository.observeCustomBarcodes() }.collectAsStateWithLifecycle(emptyList())
    val stores by remember(repository) { repository.observeStores() }.collectAsStateWithLifecycle(emptyList())
    val links by remember(repository) { repository.observeStoreProducts() }.collectAsStateWithLifecycle(emptyList())
    val redirects by remember(repository) { repository.observeCatalogRedirects() }.collectAsStateWithLifecycle(emptyMap())
    val app = LocalContext.current.applicationContext as com.mok.buylist.ShoppingApp
    val selection by app.lentaAddressSettings.current.collectAsStateWithLifecycle()
    val settings by remember(app, selection.account) { app.catalogSearchSettings.forAccount(selection.account) }.collectAsStateWithLifecycle()
    val outlet = settings.magnitStoreCode
    val magnitOffers = androidx.compose.runtime.key(repository, outlet) {
        val offers by remember(repository, outlet) {
            repository.observeLatestOutletPrices("magnit", outlet)
        }.collectAsStateWithLifecycle(emptyList())
        offers
    }
    val calculation = catalogComputation(ProductShopPriceIndex(emptyList(), emptyList(), emptyList()),
        saved, barcodeRows, custom, customCodes, stores, links, redirects, address, magnitOffers,
        resetKey = Triple(repository, address, outlet)) {
        val aliases = sharedCatalogIdentities(saved, custom, barcodeRows, customCodes, redirects)
        ProductShopPriceIndex(stores, links, emptyList(), aliases, saved, address, magnitOffers, custom)
    }
    return calculation.value
}

@Composable
private fun LentaResult(product: LentaProduct, row: ProductSearchRow, onClick: () -> Unit,
    storeLabel: String = "Лента", comparison: String = "") {
    CatalogResultCard(
        name = product.name,
        storeLabel = storeLabel,
        row = row,
        weighted = product.isWeighted == true,
        comparison = comparison,
        image = { LentaImage(product.image, Modifier.size(UiMetrics.touchTarget)) },
        onClick = onClick,
    )
}

@Composable
private fun MagnitResult(product: MagnitProduct, row: ProductSearchRow, onClick: () -> Unit, comparison: String) {
    CatalogResultCard(
        name = product.name,
        storeLabel = "Магнит",
        row = row,
        weighted = product.isWeighted,
        comparison = comparison,
        image = { LentaImage(product.image, Modifier.size(UiMetrics.touchTarget)) },
        onClick = onClick,
    )
}

fun lentaPrice(product: LentaProduct): String = if (product.price.isBlank() || product.price == "null") "—" else
    "${product.price} ₽" + if (product.isWeighted == true) "/кг" else ""

private val lentaImageLoads = Semaphore(4)
// Bound decoded image memory to 8 MiB. Disk cache remains the source
// after eviction. A scrolling row can reuse a bitmap without decoding again.
private val productBitmapCache by lazy {
    object : android.util.LruCache<String, android.graphics.Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap): Int = value.allocationByteCount
    }
}

@Composable
fun LentaImage(url: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    // Key by the actual URL so a recycled row never displays the old product.
    val bitmap = key(url) {
        val image by produceState<android.graphics.Bitmap?>(productBitmapCache.get(url), url) {
        if (value != null || !url.startsWith("https://")) return@produceState
        value = withContext(Dispatchers.IO) {
            lentaImageLoads.withPermit {
            productBitmapCache.get(url)?.let { return@withPermit it }
            runCatching {
                currentCoroutineContext().ensureActive()
                if (!url.startsWith("https://")) return@runCatching null
                val key = MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
                val file = java.io.File(context.cacheDir, "lenta_$key")
                if (!file.exists()) {
                    val c = URL(url).openConnection() as HttpURLConnection
                    try {
                        c.connectTimeout = 8000; c.readTimeout = 8000
                        if (c.responseCode != 200) error("image")
                        val limit = 2_000_000
                        if (c.contentLength > limit) error("image too large")
                        val temporary = java.io.File.createTempFile("lenta_", ".tmp", context.cacheDir)
                        try {
                            c.inputStream.use { input ->
                                temporary.outputStream().use { output ->
                                    val buffer = ByteArray(8192)
                                    var total = 0
                                    while (true) {
                                        currentCoroutineContext().ensureActive()
                                        val count = input.read(buffer)
                                        if (count < 0) break
                                        total += count
                                        if (total > limit) error("image too large")
                                        output.write(buffer, 0, count)
                                    }
                                }
                            }
                            currentCoroutineContext().ensureActive()
                            if (!temporary.renameTo(file) && !file.exists()) error("image cache")
                        } finally { temporary.delete() }
                    } finally { c.disconnect() }
                }
                currentCoroutineContext().ensureActive()
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                    file.delete()
                    return@runCatching null
                }
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1024) sample *= 2
                BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
                    ?.also { productBitmapCache.put(url, it) }
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()
            }
        }
        }
        image
    }
    val p = LocalPalette.current
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(p.field), contentAlignment = Alignment.Center) {
        val image = bitmap
        if (image != null) {
            Image(image.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        } else {
            Icon(painterResource(R.drawable.ic_product_placeholder), contentDescription = null,
                modifier = Modifier.fillMaxSize(0.5f), tint = p.iconMuted.copy(alpha = 0.75f))
        }
    }
}
