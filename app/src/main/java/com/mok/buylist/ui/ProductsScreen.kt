package com.mok.buylist.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mok.buylist.R
import com.mok.buylist.lentaCatalog
import com.mok.buylist.data.LentaProduct
import com.mok.buylist.data.validProductBarcode
import com.mok.buylist.data.nameKeyOf
import com.mok.buylist.data.matchesProductName
import com.mok.buylist.data.matchesProductSearch
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.ui.theme.Manrope
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ProductsScreen(onBack: () -> Unit, onAdd: (LentaProduct) -> Unit, viewModel: ShoppingViewModel,
    onProductClick: (String) -> Unit, variantsOnly: Boolean = false) {
    val p = LocalPalette.current
    val context = LocalContext.current
    val cloud = (context.applicationContext as com.mok.buylist.ShoppingApp).cloud
    val directory by cloud.directory.collectAsStateWithLifecycle()
    val signedIn by cloud.signedIn.collectAsStateWithLifecycle()
    val calculationScope = Triple(viewModel, signedIn, directory.me?.id)
    val canExclude = signedIn && directory.me?.let { it.admin && it.active } == true
    fun canExcludeNow(): Boolean = cloud.signedIn.value && cloud.directory.value.me?.let { it.admin && it.active } == true
    val catalog = context.lentaCatalog
    val activity = androidx.activity.compose.LocalActivity.current as? MainActivity
    val scope = rememberCoroutineScope()
    val products by catalog.products.collectAsStateWithLifecycle()
    val address by catalog.address.collectAsStateWithLifecycle()
    val catalogReady by catalog.ready.collectAsStateWithLifecycle()
    val customProducts by viewModel.customProducts.collectAsStateWithLifecycle()
    val stores by viewModel.stores.collectAsStateWithLifecycle()
    val storeLinks by viewModel.storeProducts.collectAsStateWithLifecycle()
    val archive by viewModel.archive.collectAsStateWithLifecycle()
    val bought by viewModel.bought.collectAsStateWithLifecycle()
    val knownPurchasesCalculation = catalogComputation(emptyList<ExpensePurchase>(), archive, bought, resetKey = calculationScope) { expensePurchases(archive, bought) }
    val knownPurchases by knownPurchasesCalculation
    val barcodeRows by catalog.barcodeRows.collectAsStateWithLifecycle()
    val customBarcodeRows by viewModel.customBarcodes.collectAsStateWithLifecycle()
    val batch by viewModel.batchPriceRefresh.collectAsStateWithLifecycle()
    val refresh by viewModel.priceRefresh.collectAsStateWithLifecycle()
    val magnitRefresh by viewModel.magnitPriceRefresh.collectAsStateWithLifecycle()
    val receiptRefresh by viewModel.receiptProductRefresh.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    val catalogListState = rememberLazyListState()
    var addressOpen by rememberSaveable { mutableStateOf(false) }
    var catalogMenu by remember { mutableStateOf(false) }
    var onlineQuery by rememberSaveable { mutableStateOf("") }
    var adding by rememberSaveable { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var scanningOnline by remember { mutableStateOf(false) }
    var scannedOnlineCode by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<LentaProduct?>(null) }
    var pendingCustomDelete by remember { mutableStateOf<com.mok.buylist.data.CustomProduct?>(null) }
    var createCustom by remember { mutableStateOf(false) }
    var customName by remember { mutableStateOf("") }
    var customBarcode by remember { mutableStateOf("") }
    var shownCount by rememberSaveable(query) { mutableStateOf(20) }
    val rowsCalculation = catalogComputation(emptyList<LentaProduct>(), products, query, barcodeRows, resetKey = calculationScope) {
        val search = com.mok.buylist.data.CatalogSearchQuery(query)
        val index = com.mok.buylist.data.CatalogBarcodeIndex(emptyList(), products, emptyList(), barcodeRows)
        products.mapNotNull { product ->
            val key = "lenta:${product.id}"
            if (!index.matches(key, search, product.name, product.pack)) null
            else Triple(product, search.rank(product.name, product.pack, index.codes(key)), nameKeyOf(product.name))
        }.sortedWith(compareBy<Triple<LentaProduct, Int, String>> { it.second }
            .thenBy { it.third }.thenBy { it.first.id }).map { it.first }
    }
    val rows by rowsCalculation
    val catalogRedirects by viewModel.catalogRedirects.collectAsStateWithLifecycle()
    fun refreshAction(row: ProductSearchRow): (() -> Unit)? {
        if (batch?.running == true) return null
        if (row.custom?.let { com.mok.buylist.data.receiptProviderChain(it, storeLinks, stores, customBarcodeRows) } != null)
            return if (receiptRefresh?.second == "Загрузка") null else ({ viewModel.refreshReceiptProduct(row.key) })
        if (row.custom != null && com.mok.buylist.data.magnitArticleForProduct(row.key, catalogRedirects) != null)
            return if (magnitRefresh?.second == "Загрузка") null else ({ viewModel.refreshMagnitProduct(row.key) })
        return row.lenta?.takeIf { refresh?.second != "Загрузка" }?.let { product ->
            { viewModel.refreshPrice(product.id) }
        }
    }
    val identities by viewModel.catalogIdentities.collectAsStateWithLifecycle()
    val localIndexCalculation = catalogComputation(LocalProductSearchIndex(emptyList(), emptyList()),
        customProducts, customBarcodeRows, resetKey = calculationScope) {
        LocalProductSearchIndex(customProducts, customBarcodeRows)
    }
    val localIndex by localIndexCalculation
    val ownRowsCalculation = catalogComputation(emptyList<com.mok.buylist.data.CustomProduct>(), localIndex, query,
        resetKey = calculationScope, ready = localIndexCalculation.isReady) {
        localIndex.search(query, showAllWhenBlank = true).let { rows ->
            if (query.isBlank()) rows.sortedBy { nameKeyOf(it.name) } else rows
        }
    }
    val ownRows by ownRowsCalculation
    val magnitOffers by viewModel.magnitOffers.collectAsStateWithLifecycle()
    val priceIndexCalculation = catalogComputation(ProductShopPriceIndex(emptyList(), emptyList(), emptyList()), stores, storeLinks, knownPurchases, identities, products, address, magnitOffers, customProducts, resetKey = calculationScope, ready = knownPurchasesCalculation.isReady) {
        ProductShopPriceIndex(stores, storeLinks, knownPurchases, identities, products, address, magnitOffers, customProducts)
    }
    val priceIndex by priceIndexCalculation
    val catalogRowsCalculation = catalogComputation(emptyList<ProductSearchRow>(), ownRows, rows, address, identities, customProducts, products, priceIndex, catalogRedirects, storeLinks, stores, customBarcodeRows,
        resetKey = calculationScope, ready = rowsCalculation.isReady && ownRowsCalculation.isReady && priceIndexCalculation.isReady && catalogReady) {
        val officialLentaByKey = products.associateBy { "lenta:${it.id}" }
        val officialCustomByKey = customProducts.filterNot { it.deleted }.associateBy { "custom:${it.id}" }
        val shopPrices = (ownRows.map { "custom:" + it.id } + rows.map { "lenta:" + it.id }).associateWith(priceIndex::prices)
        (ownRows.map { product ->
            ProductSearchRow.custom(product, cheapestShopPrice(shopPrices["custom:" + product.id].orEmpty())?.priceKopecks ?: product.estimatedPriceKopecks)
        } + rows.map { product ->
            ProductSearchRow.lenta(product, displayShopPrice("lenta:" + product.id, shopPrices["lenta:" + product.id].orEmpty())?.priceKopecks
                ?: searchCatalogPrice(product, address))
        }).map { row ->
            val key = identities[row.key] ?: row.key
            if (key == row.key) row else {
                val officialLenta = officialLentaByKey[key]
                val officialMagnit = officialCustomByKey[key]?.takeIf {
                    com.mok.buylist.data.magnitArticleForProduct(key, catalogRedirects) != null }
                when {
                    officialLenta != null -> ProductSearchRow.lenta(officialLenta, displayShopPrice(key, priceIndex.prices(key))?.priceKopecks ?: searchCatalogPrice(officialLenta, address))
                    officialMagnit != null -> ProductSearchRow.custom(officialMagnit, cheapestShopPrice(priceIndex.prices(key))?.priceKopecks ?: officialMagnit.estimatedPriceKopecks)
                    else -> row
                }
            }
        }.distinctBy { it.key }.sortedWith(compareBy<ProductSearchRow> { nameKeyOf(it.custom?.name ?: it.lenta?.name.orEmpty()) }.thenBy { it.key })
    }
    val catalogRows by catalogRowsCalculation
    val familyPreferences = remember(catalog) { ProductFamilyPreferences(context) }
    var localFamilies by remember(familyPreferences) { mutableStateOf(familyPreferences.read()) }
    var localExcluded by remember(familyPreferences) { mutableStateOf(familyPreferences.readExcluded()) }
    val familyAccount by cloud.catalogFamilies.collectAsStateWithLifecycle()
    val uid = directory.me?.id
    val cloudFamilies = familyAccount?.takeIf { it.account == uid && signedIn }
    val cloudEnabled = signedIn && uid != null
    LaunchedEffect(uid, signedIn) {
        if (signedIn && uid != null) {
            cloud.restoreCatalogFamilies(uid)
            cloud.signal()
        }
    }
    // Guest families are imported by the account sync, not by opening this screen.
    val confirmedFamilies = if (!signedIn) localFamilies else cloudFamilies?.visible?.groups.orEmpty()
    val excludedFamilyMembers = if (!signedIn) localExcluded else cloudFamilies?.visible?.excluded.orEmpty()
    val familyTitles = cloudFamilies?.visible?.titles.orEmpty()
    val familyCovers = cloudFamilies?.visible?.covers.orEmpty()
    val familyVariantTitles = cloudFamilies?.visible?.variantTitles.orEmpty()
    var localRejected by remember(familyPreferences) { mutableStateOf(familyPreferences.readPersonalRejected()) }
    var localUndo by remember(familyPreferences) { mutableStateOf<Map<String, Set<String>>?>(null) }
    val personalRejected = if (signedIn) cloudFamilies?.visible?.personalRejected.orEmpty() else localRejected
    val rejectedFamilies = cloudFamilies?.visible?.rejected.orEmpty() + personalRejected
    var familyBusy by remember { mutableStateOf(false) }
    fun performFamilyAdmin(action: String, members: Set<String> = emptySet(), family: String? = null, onSuccess: () -> Unit = {}) {
        if (familyBusy || !canExcludeNow()) return
        familyBusy = true
        scope.launch {
            try {
                cloud.adminMutateFamily(action, members, family)
                onSuccess()
                activity?.notifyUser("Группы товаров обновлены")
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { activity?.notifyUser("Не удалось изменить группу. Проверьте подключение.") }
            finally { familyBusy = false }
        }
    }
    // Поиск во вкладке вариантов фильтрует целые семейства, а не их отдельные SKU.
    // Это сохраняет все фасовки даже при запросе по одному названию или штрихкоду.
    val familyCatalogCalculation = catalogComputation(emptyList<ProductSearchRow>(), products, customProducts, priceIndex, address, resetKey = calculationScope, ready = priceIndexCalculation.isReady && catalogReady) {
        (
            customProducts.filterNot { it.deleted }.map { product ->
                ProductSearchRow.custom(product, cheapestShopPrice(priceIndex.prices("custom:" + product.id))?.priceKopecks
                    ?: product.estimatedPriceKopecks)
            } + products.map { product ->
                ProductSearchRow.lenta(product, displayShopPrice("lenta:" + product.id, priceIndex.prices("lenta:" + product.id))?.priceKopecks
                    ?: searchCatalogPrice(product, address))
            }
        ).sortedWith(compareBy<ProductSearchRow> { nameKeyOf(it.custom?.name ?: it.lenta?.name.orEmpty()) }.thenBy { it.key })
    }
    val familyCatalogRows by familyCatalogCalculation
    val familySuggestionsCalculation = catalogComputation(emptyMap<String, FamilySuggestion>(), variantsOnly, familyCatalogRows, confirmedFamilies, excludedFamilyMembers, rejectedFamilies, familyTitles, resetKey = calculationScope, ready = familyCatalogCalculation.isReady) {
        if (variantsOnly) productFamilySuggestions(familyCatalogRows, excludedFamilyMembers, confirmedFamilies, rejectedFamilies, familyTitles).associateBy { it.key }
        else emptyMap()
    }
    val familySuggestionsByKey by familySuggestionsCalculation
    val catalogQuery = query
    val groupedCalculation = catalogComputation(
        null as CatalogGroupedRows?, familyCatalogRows, catalogRows, confirmedFamilies, variantsOnly,
        familySuggestionsByKey, familyTitles, catalogQuery,
        resetKey = calculationScope to variantsOnly,
        ready = catalogRowsCalculation.isReady && familyCatalogCalculation.isReady &&
            (!variantsOnly || familySuggestionsCalculation.isReady),
    ) {
        val visibleKeys = catalogRows.mapTo(HashSet()) { it.key }
        val byKey = familyCatalogRows.associateBy { it.key }
        val candidates = familySuggestionsByKey.mapValues { (_, suggestion) -> suggestion.members.mapNotNull(byKey::get) }.filterValues { variants ->
            (!variantsOnly || variants.any { it.key in visibleKeys } ||
                matchesProductSearch(productFamilyDisplayName(variants.mapNotNull { it.custom?.name ?: it.lenta?.name ?: it.magnit?.name }), "", catalogQuery)) &&
                confirmedFamilies.values.none { members -> variants.all { it.key in members } }
        }
        val confirmed = confirmedFamilies.mapValues { (_, members) ->
            members.mapNotNull(byKey::get).sortedWith(compareBy<ProductSearchRow> {
                nameKeyOf(it.custom?.name ?: it.lenta?.name.orEmpty())
            }.thenBy { it.key })
        }
            .filter { (familyKey, variants) -> variants.size >= 2 && (variants.any { it.key in visibleKeys } ||
                matchesProductSearch(familyTitles[familyKey].orEmpty(), "", catalogQuery) ||
                matchesProductSearch(productFamilyDisplayName(variants.mapNotNull { it.custom?.name ?: it.lenta?.name ?: it.magnit?.name }), "", catalogQuery)) }
        val groupedKeys = confirmed.values.flatten().mapTo(HashSet()) { it.key }
        CatalogGroupedRows(confirmed, candidates, catalogRows.filterNot { it.key in groupedKeys })
    }
    val grouped = groupedCalculation.value
    val familyCandidates = grouped?.candidates.orEmpty()
    val confirmedRows = grouped?.confirmed.orEmpty()
    val ungroupedRows = grouped?.ungrouped.orEmpty()
    var selectedFamily by remember { mutableStateOf<String?>(null) }
    var manualFamilyMembers by remember(uid, signedIn) { mutableStateOf<Set<String>?>(null) }
    fun saveFamily(selection: Set<String>): String? {
        val members = expandedFamilySelection(confirmedFamilies, selection)
        if (members.size !in 2..100) return "Выберите от 2 до 100 товаров"
        if (members.any(excludedFamilyMembers::contains)) return "Товар исключён администратором"
        if (signedIn && uid == null) return "Дождитесь загрузки аккаунта"
        if (cloudEnabled) {
            val error = cloud.queueCatalogFamily(members)
            if (error != null) return error
            activity?.notifyUser("Варианты ожидают синхронизации")
        } else {
            localUndo = localFamilies
            localFamilies = confirmProductFamily(localFamilies, members)
            familyPreferences.save(localFamilies, localExcluded)
            activity?.notifyUser("Группа сохранена")
        }
        return null
    }
    val manualProducts by catalogComputation(emptyList<FamilySelectionProduct>(), familyCatalogRows, priceIndex, barcodeRows, customBarcodeRows, catalogRedirects, resetKey = calculationScope) {
        val customCodesById = customBarcodeRows.filterNot { it.deleted }.groupBy { it.productId }
        val lentaCodesById = barcodeRows.filterNot { it.deleted }.groupBy { it.productId }
        familyCatalogRows.mapNotNull { row ->
            val custom = row.custom
            val lenta = row.lenta
            val name = custom?.name ?: lenta?.name ?: return@mapNotNull null
            val codes = if (custom != null) customCodesById[custom.id].orEmpty()
                .map { it.code } + custom.barcode else lentaCodesById[lenta?.id].orEmpty()
                .map { it.code } + lenta?.ean.orEmpty()
            FamilySelectionProduct(row.key, name, lenta?.pack.orEmpty(),
                custom?.isWeighted == true || lenta?.isWeighted == true,
                codes.filter { it.isNotBlank() }.toSet(),
                priceIndex.prices(row.key).map { it.storeName }.distinct().joinToString(" · "),
                row.price?.let(::formatUiMoney), lenta?.image.orEmpty(),
                com.mok.buylist.data.magnitArticleForProduct(row.key, catalogRedirects), row.price)
        }
    }
    val familyRows = selectedFamily?.let { confirmedRows[it] ?: familyCandidates[it] }.orEmpty()
    fun excludeVariant(row: ProductSearchRow) {
        if (!canExcludeNow()) return
        if (selectedFamily == null) return
        val family = selectedFamily ?: return
        if (family in cloudFamilies?.server?.groups.orEmpty())
            performFamilyAdmin("detach", setOf(row.key), family) { selectedFamily = null }
    }
    Column(Modifier.fillMaxSize().background(p.background)) {
        Row(Modifier.fillMaxWidth().padding(start = UiMetrics.screenInset, end = UiMetrics.screenInset, top = UiMetrics.gap),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
            ProductSearch(query, {
                if (query.trim() != it.trim()) scope.launch { catalogListState.scrollToItem(0) }
                query = it
            }, Modifier.weight(1f), trailing = {
                if (!variantsOnly) Box {
                    IconButton(onClick = { catalogMenu = true }) {
                        Icon(painterResource(R.drawable.ic_more), "Действия каталога", tint = p.text, modifier = Modifier.size(24.dp))
                    }
                    AppDropdownMenu(expanded = catalogMenu, onDismissRequest = { catalogMenu = false }) {
                        AppDropdownMenuItem(text = { Text("Сканировать штрихкод") }, onClick = { catalogMenu = false; scanning = true })
                        AppDropdownMenuItem(text = { Text("Найти в магазинах") }, onClick = {
                            catalogMenu = false; onlineQuery = query; scannedOnlineCode = null; adding = true
                        })
                        AppDropdownMenuItem(text = { Text("Создать свой товар") }, onClick = {
                            catalogMenu = false
                            customName = query.takeUnless { it.all(Char::isDigit) }.orEmpty()
                            customBarcode = query.takeIf { it.all(Char::isDigit) }.orEmpty()
                            createCustom = true
                        })
                    }
                }
            })
            if (variantsOnly) FreshCutToolbarAction(R.drawable.ic_plus, "Создать группу",
                { manualFamilyMembers = emptySet() },
                enabled = !familyBusy && (!signedIn || uid != null) &&
                    manualProducts.count { it.key !in excludedFamilyMembers } >= 2)
        }
        if (!variantsOnly && (products.isNotEmpty() || customProducts.any { !it.deleted && (com.mok.buylist.data.magnitArticleForProduct("custom:" + it.id, catalogRedirects) != null || com.mok.buylist.data.receiptProviderChain(it, storeLinks, stores, customBarcodeRows) != null) })) Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(productCountLabel(ownRows.size + rows.size), color = p.textSecondary, fontSize = 12.sp)
            val running = batch?.takeIf { it.running }
            if (running != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${running.completed}/${running.total}", color = p.textSecondary, fontSize = 12.sp)
                    TextButton(onClick = viewModel::stopBatchRefresh, enabled = !running.stopping) {
                        Text(if (running.stopping) "Остановка…" else "Остановить",
                            color = if (running.stopping) p.textSecondary else p.error)
                    }
                }
            } else {
                TextButton(onClick = viewModel::refreshAllPrices) {
                    Icon(painterResource(R.drawable.ic_sync), null, Modifier.size(18.dp), tint = p.text)
                    Text("  Обновить данные", color = p.text)
                }
            }
        }
        if (variantsOnly) {
            val canUndo = if (signedIn) cloudFamilies?.pending?.isNotEmpty() == true || cloudFamilies?.server?.canUndo == true else localUndo != null
            if (canUndo) TextButton(enabled = !familyBusy, onClick = {
                if (!signedIn) {
                    localUndo?.let { previous ->
                        localFamilies = previous
                        familyPreferences.save(localFamilies, localExcluded)
                        localUndo = null
                    }
                } else {
                    familyBusy = true
                    scope.launch {
                        try {
                            val error = cloud.undoLatestFamilyConfirmation()
                            activity?.notifyUser(error ?: "Объединение отменено")
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: Exception) { activity?.notifyUser("Не удалось отменить объединение") }
                        finally { familyBusy = false }
                    }
                }
            }, modifier = Modifier.padding(horizontal = 20.dp)) { Text("Отменить последнее объединение", color = p.text) }
            if (personalRejected.isNotEmpty()) TextButton(enabled = !familyBusy, onClick = {
                if (!signedIn) {
                    localRejected = emptySet()
                    familyPreferences.savePersonalRejected(localRejected)
                } else {
                    familyBusy = true
                    scope.launch {
                        try {
                            val error = cloud.resetPersonalFamilyRejections()
                            activity?.notifyUser(error ?: "Предложения восстановлены")
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: Exception) { activity?.notifyUser("Не удалось восстановить предложения") }
                        finally { familyBusy = false }
                    }
                }
            }, modifier = Modifier.padding(horizontal = 20.dp)) { Text("Восстановить скрытые предложения", color = p.text) }
            if (cloudEnabled) {
                cloudFamilies?.issue?.let {
                    Text(it, color = p.textSecondary, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 20.dp))
                }
                if ((cloudFamilies?.pending?.size ?: 0) > 0) Text("Ожидают синхронизации: ${cloudFamilies?.pending?.size ?: 0}",
                    color = p.textSecondary, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 20.dp))
            }
            when {
                grouped == null -> FreshCutLoading("Загружаем каталог…", Modifier.weight(1f))
                familyCandidates.isEmpty() && confirmedRows.isEmpty() -> FreshCutEmptyState(
                    icon = if (query.isBlank()) R.drawable.ic_package else R.drawable.ic_search,
                    title = if (query.isBlank()) "Нет возможных вариантов" else stringResource(R.string.empty_search_title),
                    description = if (query.isBlank()) "Здесь появятся товары с похожими названиями и разными фасовками." else stringResource(R.string.empty_search_description),
                    modifier = Modifier.weight(1f),
                )
                else -> LazyColumn(Modifier.weight(1f), state = catalogListState, overscrollEffect = null,
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items((confirmedRows + familyCandidates).entries.toList(), key = { it.key }) { (key, variants) ->
                        ProductFamilyRow(variants, familyTitles[key], familySuggestionsByKey[key]?.let(::familySuggestionLabel), coverKey = familyCovers[key], onClick = { selectedFamily = key })
                    }

                }
            }
        } else if (grouped == null) {
            FreshCutLoading("Загружаем каталог…", Modifier.weight(1f))
        } else if (ungroupedRows.isEmpty() && confirmedRows.isEmpty()) {
            FreshCutEmptyState(
                icon = if (query.isBlank()) R.drawable.ic_package else R.drawable.ic_search,
                title = stringResource(if (query.isBlank()) R.string.empty_catalog_title else R.string.empty_search_title),
                description = stringResource(if (query.isBlank()) R.string.empty_catalog_description else R.string.empty_search_description),
                modifier = Modifier.weight(1f),
            )
        } else LazyColumn(Modifier.weight(1f), state = catalogListState, overscrollEffect = null, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(confirmedRows.entries.toList(), key = { it.key }) { (key, variants) ->
                ProductFamilyRow(variants, familyTitles[key], coverKey = familyCovers[key], onClick = { selectedFamily = key })
            }
            items(ungroupedRows.take(shownCount), key = { it.key }) { row ->
                CatalogProductManagementRow(row, priceIndex.prices(row.key),
                    onOpen = { onProductClick(row.key) },
                    onAdd = {
                        row.custom?.let { product ->
                            viewModel.addCustomProduct(product) { added ->
                                activity?.notifyUser(if (added) "Добавлено в список" else "Уже в списке")
                            }
                        } ?: row.lenta?.let(onAdd)
                    },
                    onRefresh = refreshAction(row),
                    onDelete = { pendingCustomDelete = row.custom; pendingDelete = row.lenta },
                )
            }
            if (shownCount < ungroupedRows.size) item {
                FreshCutSecondaryButton("Показать ещё", { shownCount += 20 })
            }
        }
        if (!variantsOnly && grouped != null && ungroupedRows.isEmpty() && confirmedRows.isEmpty()) Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            SheetActionButton(onClick = {
                customName = query.takeUnless { it.all(Char::isDigit) }.orEmpty()
                customBarcode = query.takeIf { it.all(Char::isDigit) }.orEmpty()
                createCustom = true
            }) { Text("Создать свой товар") }
        }
    }
    if (createCustom) {
        CustomProductCreationSheet(
            initialName = customName,
            initialBarcode = customBarcode,
            onCreate = viewModel::addManualProduct,
            onChooseLenta = { product, onResult ->
                viewModel.addProduct(product) { added -> onResult(added) }
            },
            onDismiss = { createCustom = false },
            onCreated = {
                createCustom = false
                activity?.notifyUser("Товар добавлен в базу и список")
            },
        )
    }
    if (adding) {
        val catalogSearch = rememberCatalogSearchSession()
        ProductPickerSheet(onDismiss = { adding = false }, title = "Добавить продукт", heightFraction = 0.85f) { dismissKeyboard ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ProductSearch(onlineQuery, { onlineQuery = it; scannedOnlineCode = null }, Modifier.weight(1f))
                    IconButton(onClick = { dismissKeyboard(); scanningOnline = true }) {
                        Icon(painterResource(R.drawable.ic_camera), "Поиск по штрихкоду", tint = p.text)
                    }
                }
                CatalogSearchSourceMenu(catalogSearch)
                LentaSuggestions(onlineQuery, Modifier.weight(1f), onAdd = { product ->
                    dismissKeyboard()
                    scope.launch {
                        val chosen = if ((product.ean.isBlank() || product.ean == "null") && scannedOnlineCode == onlineQuery) product.copy(ean = onlineQuery) else product
                        catalog.save(chosen, scannedOnlineCode?.takeIf { it == onlineQuery }
                            ?: onlineQuery.trim().takeIf { validProductBarcode(it) &&
                                com.mok.buylist.sync.possiblePackagingBarcodeMatch(product.ean, it) })
                        adding = false
                        activity?.notifyUser("Товар сохранён")
                    }
                }, onSettings = { dismissKeyboard(); addressOpen = true },
                    onlineOnly = catalogSearch.source != com.mok.buylist.data.CatalogSearchSource.LOCAL,
                    customResults = if (catalogSearch.source == com.mok.buylist.data.CatalogSearchSource.LOCAL) {
                        localIndex.search(onlineQuery, minLength = 2).map { ProductSearchRow.custom(it) }
                    } else emptyList(),
                    customContent = { row, comparison -> LocalProductResultRow(row, comparison) {
                        adding = false; activity?.notifyUser("Товар уже в каталоге")
                    } },
                    session = catalogSearch,
                    onMagnit = { product ->
                        dismissKeyboard()
                        viewModel.importMagnitProduct(product, false) { saved, _, issue ->
                            if (saved != null) { adding = false; activity?.notifyUser("Товар сохранён") }
                            else activity?.notifyUser(issue ?: "Не удалось сохранить товар")
                        }
                    })
        }
    }
    manualFamilyMembers?.let { initial ->
        ManualProductFamilySheet(manualProducts, confirmedFamilies, excludedFamilyMembers, initial,
            titles = familyTitles, covers = familyCovers, variantTitles = familyVariantTitles,
            onDismiss = { manualFamilyMembers = null },
            onConfirm = { members ->
                val error = saveFamily(members)
                if (error == null) manualFamilyMembers = null
                error
            })
    }
    if (familyRows.isNotEmpty()) AppSheet(
        onDismissRequest = { selectedFamily = null },
        containerColor = p.sheet,
        title = { SheetHeader("Варианты товара") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (selectedFamily in confirmedFamilies.keys) "Цены и упаковки сохранены отдельно." else "Проверьте совпадение товаров перед группировкой.",
                    color = p.textSecondary, fontSize = 13.sp)
                if (selectedFamily in confirmedFamilies.keys) FreshCutSecondaryButton("Добавить варианты", {
                    val members = confirmedFamilies[selectedFamily].orEmpty()
                    selectedFamily = null
                    manualFamilyMembers = members
                }, enabled = !familyBusy)
                if (selectedFamily !in confirmedFamilies) FreshCutSecondaryButton("Отклонить предложение", {
                    val members = familyRows.map { it.key }.toSet()
                    if (canExclude) performFamilyAdmin("reject", members) { selectedFamily = null }
                    else if (signedIn) {
                        val error = cloud.queuePersonalFamilyRejection(members)
                        if (error == null) selectedFamily = null else activity?.notifyUser(error)
                    } else {
                        localRejected = localRejected + setOf(members)
                        familyPreferences.savePersonalRejected(localRejected)
                        selectedFamily = null
                    }
                }, enabled = !familyBusy && (!signedIn || uid != null))
                familyRows.sortedWith(compareBy<ProductSearchRow> { it.normalized == null }
                    .thenBy { it.normalized?.kopecks }.thenBy { it.key }).forEach { row ->
                    key(row.key) {
                        CatalogProductManagementRow(row, priceIndex.prices(row.key),
                            onOpen = { selectedFamily = null; onProductClick(row.key) },
                            onAdd = {
                                selectedFamily = null
                                row.custom?.let { product ->
                                    viewModel.addCustomProduct(product) { added ->
                                        activity?.notifyUser(if (added) "Добавлено в список" else "Уже в списке")
                                    }
                                } ?: row.lenta?.let(onAdd)
                            },
                            onRefresh = refreshAction(row),
                            variantTitle = if (selectedFamily in confirmedFamilies) familyVariantTitles[row.key] else null,
                            onExclude = if (canExclude && !familyBusy && selectedFamily in cloudFamilies?.server?.groups.orEmpty()) ({ excludeVariant(row) }) else null,
                            onDelete = {
                                selectedFamily = null
                                pendingCustomDelete = row.custom
                                pendingDelete = row.lenta
                            },
                        )
                    }
                }
            }
        },
        confirmButton = {
            val key = selectedFamily
            if (key != null && key in confirmedFamilies) {
                if (canExclude && key in cloudFamilies?.server?.groups.orEmpty()) SheetActionButton(enabled = !familyBusy, onClick = {
                    performFamilyAdmin("ungroup", family = key) { selectedFamily = null }
                }) { Text("Разгруппировать") }
            } else {
                SheetActionButton(onClick = {
                    val members = familyRows.map { it.key }.toSet()
                    if (members.size < 2) return@SheetActionButton
                    val error = saveFamily(members)
                    if (error != null) { activity?.notifyUser(error); return@SheetActionButton }
                    selectedFamily = null
                }) { Text("Объединить варианты") }
            }
        }
    )
    if (addressOpen) LentaSettings { addressOpen = false }
    if (scanning || scanningOnline) BarcodeScannerSheet(onDismiss = { scanning = false; scanningOnline = false }, onCode = { code ->
        if (scanningOnline) { onlineQuery = code; scannedOnlineCode = code } else query = code
        scanning = false; scanningOnline = false
    })
    pendingCustomDelete?.let { product ->
        AppSheet(
            onDismissRequest = { pendingCustomDelete = null },
            containerColor = p.sheet,
            title = { SheetHeader("Удалить товар?") }, minBodyHeight = 230.dp,
            text = {
                Text("«${product.name}» исчезнет из базы продуктов. История покупок сохранится.",
                    color = p.textSecondary)
            },
            confirmButton = {
                SheetActionButton(destructive = true, onClick = {
                    viewModel.deleteCustomProduct(product.id) { deleted ->
                        pendingCustomDelete = null
                        if (!deleted) activity?.notifyUser("Не удалось удалить товар")
                    }
                }) { Text("Удалить") }
            },
        )
    }
    pendingDelete?.let { product ->
        AppSheet(onDismissRequest = { pendingDelete = null }, containerColor = p.sheet,
            title = { Text(product.name, color = p.text, fontWeight = FontWeight.ExtraBold) },
            text = { Text(stringResource(R.string.products_delete_text), color = p.textSecondary) },
            confirmButton = { SheetActionButton(onClick = { scope.launch { catalog.removeById(product.id); pendingDelete = null } }, destructive = true) { Text(stringResource(R.string.products_delete)) } },
            dismissButton = { SheetActionButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

private data class CatalogGroupedRows(
    val confirmed: Map<String, List<ProductSearchRow>>,
    val candidates: Map<String, List<ProductSearchRow>>,
    val ungrouped: List<ProductSearchRow>,
)

@Composable
private fun CatalogProductArtwork(row: ProductSearchRow) {
    CatalogIdentityArtwork(row.key, row.custom?.name ?: row.lenta?.name.orEmpty(),
        row.lenta?.image.orEmpty(), row.custom?.id?.let { com.mok.buylist.data.magnitExternalId(it) },
        Modifier.size(44.dp))
}

@Composable
private fun ProductFamilyRow(variants: List<ProductSearchRow>, title: String?, reason: String? = null, coverKey: String? = null, onClick: () -> Unit) {
    val representative = variants.firstOrNull { it.key == coverKey } ?: cheapestFamilyVariant(variants) ?: return
    val name = title ?: productFamilyDisplayName(variants.mapNotNull { it.custom?.name ?: it.lenta?.name ?: it.magnit?.name })
    val best = variants.mapNotNull { it.normalized }.groupBy { it.unit }.values.map { prices -> prices.minBy { it.kopecks } }
    FreshCutListRow(R.drawable.ic_package, name,
        "Вариантов: ${variants.size}" + best.joinToString("") { " · от " + it.label() } + (reason?.let { " · $it" } ?: ""),
        onClick = onClick, leading = { CatalogProductArtwork(representative) })
}

@Composable
private fun CatalogProductManagementRow(
    row: ProductSearchRow,
    prices: List<ProductShopPrice>,
    onOpen: () -> Unit,
    onAdd: () -> Unit,
    onRefresh: (() -> Unit)?,
    onDelete: () -> Unit,
    onExclude: (() -> Unit)? = null,
    variantTitle: String? = null,
) {
    val p = LocalPalette.current
    val name = row.custom?.name ?: row.lenta?.name.orEmpty()
    val weighted = row.custom?.isWeighted == true || row.lenta?.isWeighted == true
    val subtitle = (listOfNotNull(if (weighted) "Весовой" else row.normalized?.label(),
        "Лента".takeIf { row.lenta != null }) + prices.map { it.storeName })
        .distinct().joinToString(" · ").ifBlank { "Свой товар" }
    var menu by remember(row.key) { mutableStateOf(false) }
    FreshCutListRow(R.drawable.ic_package, variantTitle ?: name, if (variantTitle.isNullOrBlank()) subtitle else "$name · $subtitle",
        value = row.price?.let { formatUiMoney(it) + if (weighted) "/кг" else "" },
        onClick = onOpen, leading = { CatalogProductArtwork(row) },
        trailing = {
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.size(UiMetrics.touchTarget)) {
                    Icon(painterResource(R.drawable.ic_more), "Действия с товаром", Modifier.size(20.dp), tint = p.textSecondary)
                }
                AppDropdownMenu(menu, { menu = false }) {
                    AppDropdownMenuItem(text = { Text("Добавить в список") }, onClick = { menu = false; onAdd() })
                    if (onRefresh != null) AppDropdownMenuItem(text = { Text("Обновить информацию") },
                        onClick = { menu = false; onRefresh() })
                    if (onExclude != null) AppDropdownMenuItem(text = { Text("Исключить из группы") },
                        onClick = { menu = false; onExclude() })
                    AppDropdownMenuItem(text = { Text("Удалить товар", color = p.error) },
                        onClick = { menu = false; onDelete() })
                }
            }
        })
}
