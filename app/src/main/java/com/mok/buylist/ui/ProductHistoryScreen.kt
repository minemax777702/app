package com.mok.buylist.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.border
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mok.buylist.R
import com.mok.buylist.data.AppUser
import com.mok.buylist.data.nameKeyOf
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.ui.theme.UiTextStyles
import com.mok.buylist.lentaCatalog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.math.BigDecimal
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

private fun historyMoney(value: Long): String = formatUiMoney(value)

internal data class PriceSummary(val type: String, val min: Long, val max: Long, val average: Long)

internal enum class PricePeriod(val title: String) {
    MONTH("Месяц"), HALF_YEAR("6 месяцев"), YEAR("Год"), ALL("Всё время")
}

internal fun pricesForPeriod(rows: List<ExpensePurchase>, period: PricePeriod, today: LocalDate, zone: ZoneId): List<ExpensePurchase> {
    val start = when (period) {
        PricePeriod.MONTH -> today.minusMonths(1).plusDays(1)
        PricePeriod.HALF_YEAR -> today.minusMonths(6).plusDays(1)
        PricePeriod.YEAR -> today.minusYears(1).plusDays(1)
        PricePeriod.ALL -> null
    }
    return rows.filter { row ->
        val day = expenseDate(row, zone)
        !day.isAfter(today) && (start == null || !day.isBefore(start))
    }
}

internal fun priceSummaries(rows: List<ExpensePurchase>): List<PriceSummary> =
    rows.filter { it.unitPrice != null }.groupBy { it.priceType }.map { (type, group) ->
        val values = group.map { it.unitPrice!! }
        val sum = values.fold(BigInteger.ZERO) { acc, value -> acc + BigInteger.valueOf(value) }
        PriceSummary(type, values.min(), values.max(), sum.divide(BigInteger.valueOf(values.size.toLong())).longValueExact())
    }.sortedBy { it.type }

@Composable
internal fun ProductHistoryScreen(purchases: List<ExpensePurchase>, onProductClick: (String) -> Unit, onBack: () -> Unit,
    navigation: @Composable () -> Unit = {}, images: Map<String, String> = emptyMap(),
    redirects: Map<String, String> = emptyMap(), familyIndex: ShoppingFamilyIndex? = null) {
    val p = LocalPalette.current
    val zone = ZoneId.systemDefault()
    val formatter = remember { DateTimeFormatter.ofPattern("dd.MM.yyyy") }
    var query by rememberSaveable { mutableStateOf("") }
    var shownCount by rememberSaveable(query) { mutableIntStateOf(5) }
    val productsCalculation = catalogComputation(emptyList<ExpensePurchase>(), purchases, query, familyIndex) {
        val visible = purchases.filter { it.productKey.startsWith("lenta:") || it.productKey.startsWith("custom:") }
        (familyIndex?.groupedPurchases(visible) ?: visible)
            .groupBy { it.productKey }.map { (_, rows) -> rows.maxBy { it.at } }
            .filter { row -> nameKeyOf(row.name).contains(nameKeyOf(query)) || familyIndex?.family(row.productKey)?.rows?.any { nameKeyOf(familyRowName(it)).contains(nameKeyOf(query)) } == true }
            .sortedBy { nameKeyOf(it.name) }
    }
    val products by productsCalculation
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().background(p.background)) {
        SubScreenHeader("История покупок", onBack)
        ProductSearch(query, { query = it }, Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp))
        if (!productsCalculation.isReady) {
            FreshCutLoading("Загружаем историю…", Modifier.weight(1f))
        } else if (products.isEmpty()) {
            FreshCutEmptyState(R.drawable.ic_history,
                stringResource(if (query.isBlank()) R.string.empty_purchases_title else R.string.empty_search_title),
                modifier = Modifier.weight(1f).padding(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
                description = stringResource(if (query.isBlank()) R.string.empty_purchases_description else R.string.empty_name_search_description))
        } else LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp,
            bottom = 24.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(products.take(shownCount), key = { it.productKey }) { product ->
                FreshCutListRow(R.drawable.ic_package, product.name,
                    "Последняя покупка: ${formatter.format(expenseDate(product, zone))}",
                    onClick = { onProductClick(product.productKey) },
                    leading = {
                        val representative = familyIndex?.family(product.productKey)?.representative
                        val identity = representative?.key ?: product.productKey
                        val key = redirects[identity] ?: identity
                        CatalogIdentityArtwork(key, product.name, images[key].orEmpty(),
                            com.mok.buylist.data.magnitArticleForProduct(key, redirects), Modifier.size(UiMetrics.touchTarget))
                    })
            }
            if (shownCount < products.size) item {
                FreshCutSecondaryButton("Показать ещё", { shownCount += 5 })
            }
        }
        navigation()
    }
}

@Composable
internal fun ProductDetailsScreen(productKey: String, purchases: List<ExpensePurchase>, users: List<AppUser>,
    viewModel: ShoppingViewModel, onBack: () -> Unit, navigation: @Composable () -> Unit = {}) {
    val p = LocalPalette.current
    val zone = ZoneId.systemDefault()
    val catalog = LocalContext.current.lentaCatalog
    val products by catalog.products.collectAsStateWithLifecycle()
    val barcodeRows by catalog.barcodeRows.collectAsStateWithLifecycle()
    val address by catalog.address.collectAsStateWithLifecycle()
    val refresh by viewModel.priceRefresh.collectAsStateWithLifecycle()
    val magnitRefresh by viewModel.magnitPriceRefresh.collectAsStateWithLifecycle()
    val receiptRefresh by viewModel.receiptProductRefresh.collectAsStateWithLifecycle()
    val batchRefresh by viewModel.batchPriceRefresh.collectAsStateWithLifecycle()
    val customProducts by viewModel.customProducts.collectAsStateWithLifecycle()
    val stores by viewModel.stores.collectAsStateWithLifecycle()
    val storeLinks by viewModel.storeProducts.collectAsStateWithLifecycle()
    val customBarcodeRows by viewModel.customBarcodes.collectAsStateWithLifecycle()
    val catalogRedirects by viewModel.catalogRedirects.collectAsStateWithLifecycle()
    val identities by viewModel.catalogIdentities.collectAsStateWithLifecycle()
    val sharedKey = identities[productKey] ?: productKey
    val displayKey = sharedKey
    val product = products.firstOrNull { "lenta:${it.id}" == displayKey }
    val ownProduct = customProducts.firstOrNull { !it.deleted && "custom:${it.id}" == displayKey }
    val cloud = (LocalContext.current.applicationContext as com.mok.buylist.ShoppingApp).cloud
    val directory by cloud.directory.collectAsStateWithLifecycle()
    val signedIn by cloud.signedIn.collectAsStateWithLifecycle()
    val authority by cloud.catalogCardAuthority.collectAsStateWithLifecycle()
    val uid = directory.me?.id
    LaunchedEffect(uid, signedIn) {
        if (signedIn && uid != null) cloud.restoreCatalogCardAuthority(uid)
    }
    val calculationScope = Triple(productKey, uid, signedIn)
    val actualCardKey = displayKey
    val lockedFields = authority?.takeIf { signedIn && it.account == uid }?.fields?.get(actualCardKey).orEmpty()
    val nameLocked = "name" in lockedFields
    val unitLocked = "weighted" in lockedFields
    val codesLocked = "barcodes" in lockedFields
    val providerAliases = identities.filterValues { it == sharedKey }
    val magnitArticle = com.mok.buylist.data.magnitArticleForProduct(sharedKey, providerAliases)
    val receiptChain = ownProduct?.let {
        com.mok.buylist.data.receiptProviderChain(it, storeLinks, stores, customBarcodeRows)
    }

    val rowsCalculation = catalogComputation(emptyList<ExpensePurchase>(), purchases, sharedKey, identities, resetKey = calculationScope) {
        purchases.filter { (identities[it.productKey] ?: it.productKey) == sharedKey }
            .sortedByDescending { it.at }
    }
    val rows by rowsCalculation
    val magnitOffers by viewModel.magnitOffers.collectAsStateWithLifecycle()
    val shopPrices by catalogComputation(emptyList<ProductShopPrice>(), sharedKey, stores, storeLinks, rows, identities, products, address, magnitOffers, customProducts, resetKey = calculationScope) {
        productShopPrices(productKey, stores, storeLinks, rows, identities, products, address, magnitOffers, customProducts)
    }
    val barcodes = remember(product?.id, ownProduct?.id, barcodeRows, customBarcodeRows) {
        if (product != null) barcodeRows.filter { it.productId == product.id && !it.deleted }.map { it.code }.sorted()
        else customBarcodeRows.filter { it.productId == ownProduct?.id && !it.deleted }.map { it.code }.sorted()
    }
    val activity = androidx.activity.compose.LocalActivity.current as? MainActivity
    val scope = rememberCoroutineScope()
    var editingBarcode by remember(productKey) { mutableStateOf<String?>(null) }
    var barcodeInput by remember(productKey) { mutableStateOf("") }
    var barcodeError by remember(productKey) { mutableStateOf<String?>(null) }
    var deletingBarcode by remember(productKey) { mutableStateOf<String?>(null) }
    var barcodeEditorOpen by remember(productKey) { mutableStateOf(false) }
    var scanningBarcode by remember(productKey) { mutableStateOf(false) }
    var barcodeSaving by remember(productKey) { mutableStateOf(false) }
    var editingOwnDetails by remember(productKey) { mutableStateOf(false) }
    var ownDetailsMenuOpen by remember(productKey) { mutableStateOf(false) }
    var ownNameInput by remember(productKey) { mutableStateOf("") }
    var ownPriceInput by remember(productKey) { mutableStateOf("") }
    var ownWeighted by remember(productKey) { mutableStateOf(false) }
    var ownDetailsError by remember(productKey) { mutableStateOf<String?>(null) }
    var savingOwnDetails by remember(productKey) { mutableStateOf(false) }
    var deleteOwnPending by remember(productKey) { mutableStateOf(false) }
    var editingStoreLink by remember(productKey) { mutableStateOf(false) }
    var initialLink by remember(productKey) { mutableStateOf<Pair<String?, String>?>(null) }
    var linkedStore by remember(productKey) { mutableStateOf<com.mok.buylist.data.ShoppingStore?>(null) }
    var linkedPrice by remember(productKey) { mutableStateOf("") }
    var linkError by remember(productKey) { mutableStateOf<String?>(null) }
    var savingLink by remember(productKey) { mutableStateOf(false) }
    var pendingLinkRemoval by remember(productKey) { mutableStateOf<String?>(null) }
    var editingPurchase by remember(productKey) { mutableStateOf<ExpensePurchase?>(null) }
    var purchasePrice by remember(productKey) { mutableStateOf("") }
    var purchaseStore by remember(productKey) { mutableStateOf<com.mok.buylist.data.ShoppingStore?>(null) }
    var purchasePriceRevision by remember(productKey) { mutableIntStateOf(0) }
    var purchaseError by remember(productKey) { mutableStateOf<String?>(null) }
    var savingPurchase by remember(productKey) { mutableStateOf(false) }
    var detailTab by rememberSaveable(productKey) { mutableIntStateOf(0) }
    var historyStoresExpanded by rememberSaveable(productKey) { mutableStateOf(false) }
    var historyTripsExpanded by rememberSaveable(productKey) { mutableStateOf(false) }
    LaunchedEffect(detailTab) { if (detailTab > 1) { detailTab = 0 } }
    val historyOpen = detailTab == 1
    var barcodeExpanded by rememberSaveable(productKey) { mutableStateOf(false) }
    var priceFiltersOpen by rememberSaveable(productKey) { mutableStateOf(false) }
    var priceUnit by rememberSaveable(productKey) { mutableStateOf<String?>(null) }
    var historyCount by rememberSaveable(productKey) { mutableIntStateOf(5) }
    var tripCount by rememberSaveable(productKey) { mutableIntStateOf(5) }
    var openedTrip by rememberSaveable(productKey) { mutableStateOf<String?>(null) }
    val archive by viewModel.archive.collectAsStateWithLifecycle()
    val profile by viewModel.profile.collectAsStateWithLifecycle()
    val days by catalogComputation(emptyList<java.time.LocalDate>(), rows, zone, resetKey = calculationScope) { rows.map { expenseDate(it, zone) }.distinct() }
    val interval by catalogComputation(null as Long?, days, resetKey = calculationScope) { averagePurchaseInterval(days) }
    var pricePeriod by rememberSaveable { mutableStateOf(PricePeriod.MONTH) }
    var priceStoreFilter by rememberSaveable(productKey) { mutableStateOf<String?>(null) }
    val today = LocalDate.now(zone)
    val weightedCatalog = product?.isWeighted ?: ownProduct?.isWeighted
        ?: (rows.isNotEmpty() && rows.all { it.weightGrams != null })
    val defaultUnit = if (weightedCatalog) "kg" else "piece"
    val effectiveUnit = priceUnit ?: defaultUnit
    val pricedRows by catalogComputation(emptyList<ExpensePurchase>(), rows, priceStoreFilter, effectiveUnit, resetKey = calculationScope) {
        rows.filter { (priceStoreFilter == null || it.storeId == priceStoreFilter) &&
            (if (it.weightGrams != null) "kg" else "piece") == effectiveUnit }
    }
    fun storeLabel(id: String?): String = if (id == null) "Все магазины" else
        stores.firstOrNull { it.id == id }?.name ?: if (id.isBlank()) "Без магазина" else "Другой магазин"
    if (priceFiltersOpen) {
        var draftPeriod by remember { mutableStateOf(pricePeriod) }
        var draftStore by remember { mutableStateOf(priceStoreFilter) }
        var draftUnit by remember { mutableStateOf(effectiveUnit) }
        FreshCutFilterSheet(
            title = "Фильтры графика",
            onDismiss = { priceFiltersOpen = false },
            onReset = { draftPeriod = PricePeriod.MONTH; draftStore = null; draftUnit = defaultUnit },
            onApply = { pricePeriod = draftPeriod; priceStoreFilter = draftStore; priceUnit = draftUnit; priceFiltersOpen = false },
        ) {
            FilterSelect("Период", draftPeriod.title, PricePeriod.entries.map { it.title }) { draftPeriod = PricePeriod.entries[it] }
            val ids = listOf<String?>(null) + (rows.map { it.storeId } + shopPrices.map { it.storeId }).distinct()
            FilterSelect("Магазин", storeLabel(draftStore), ids.map(::storeLabel)) { draftStore = ids[it] }
            FilterSelect("Единица цены", if (draftUnit == "kg") "За кг" else "За штуку", listOf("За штуку", "За кг")) {
                draftUnit = if (it == 1) "kg" else "piece"
            }
        }
    }
    val periodRows by catalogComputation(emptyList<ExpensePurchase>(), pricedRows, pricePeriod, today, zone, resetKey = calculationScope) {
        pricesForPeriod(pricedRows, pricePeriod, today, zone)
    }
    val pointsCalculation = catalogComputation(emptyList<ProductPricePoint>(), periodRows, shopPrices, ownProduct, weightedCatalog, effectiveUnit, priceStoreFilter, pricePeriod, today, zone, resetKey = calculationScope) {
        productPriceChartPoints(periodRows, shopPrices, ownProduct, weightedCatalog, effectiveUnit,
            priceStoreFilter, pricePeriod, today, zone)
    }
    val points by pointsCalculation
    val formatter = remember { DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm") }
    val buyers = remember(users) { users.associate { it.id to it.name } }
    val trip = archive.firstOrNull { it.uid == openedTrip }
    if (trip != null) {
        ArchiveScreen(listOf(trip), onBack = { openedTrip = null }, onOpenStats = null,
            onRepeat = { names, quantities, events -> viewModel.repeatArchived(names, quantities, events) { openedTrip = null } },
            onDelete = { viewModel.deleteArchived(it); openedTrip = null }, users = users,
            meId = profile?.id.orEmpty(), initiallyExpandedId = trip.id, viewModel = viewModel, navigation = navigation)
        return
    }
    LaunchedEffect(codesLocked) {
        if (codesLocked) {
            scanningBarcode = false
            barcodeEditorOpen = false
            deletingBarcode = null
        }
    }
    if (scanningBarcode && !codesLocked) {
        BarcodeScannerSheet(
            onDismiss = {
                scanningBarcode = false
                barcodeEditorOpen = true
            },
            onCode = { code ->
                scanningBarcode = false
                barcodeEditorOpen = true
                barcodeInput = code
                barcodeError = null
            },
        )
    }
    if (barcodeEditorOpen && !scanningBarcode && !codesLocked && (product != null || ownProduct != null)) {
        AppSheet(
            onDismissRequest = { if (!barcodeSaving) barcodeEditorOpen = false },
            required = barcodeSaving,
            hasUnsavedChanges = barcodeInput != editingBarcode.orEmpty(),
            containerColor = p.sheet,
            title = { SheetHeader(if (editingBarcode == null) "Добавить штрихкод" else "Изменить штрихкод") }, minBodyHeight = 280.dp,
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SheetTextField(
                        value = barcodeInput,
                        onValueChange = { barcodeInput = it.filter(Char::isDigit).take(14); barcodeError = null },
                        hint = "EAN-8, UPC-A, EAN-13 или GTIN-14",
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        isError = barcodeError != null,
                    )
                    FreshCutListRow(R.drawable.ic_camera, "Сканировать камерой", "",
                        onClick = { if (!barcodeSaving) { barcodeEditorOpen = false; scanningBarcode = true } })
                    SheetFormError(barcodeError)
                }
            },
            confirmButton = {
                SheetActionButton(enabled = !barcodeSaving && barcodeInput.isNotBlank(), onClick = {
                    barcodeSaving = true
                    scope.launch {
                        try {
                            val previous = editingBarcode
                            val error = if (product != null) {
                                if (previous == null) catalog.addBarcode(product.id, barcodeInput)
                                else catalog.editBarcode(product.id, previous, barcodeInput)
                            } else {
                                val customId = ownProduct?.id
                                if (customId == null) "Товар не найден" else {
                                    // Repository methods are exposed as callbacks through the ViewModel.
                                    // The callback owns editor state rather than waiting in a coroutine.
                                    viewModel.changeCustomBarcode(customId, previous, barcodeInput) { outcome ->
                                        barcodeError = outcome
                                        if (outcome == null) barcodeEditorOpen = false
                                        barcodeSaving = false
                                    }
                                    return@launch
                                }
                            }
                            if (error == null) barcodeEditorOpen = false else barcodeError = error
                        } catch (_: Exception) {
                            barcodeError = "Не удалось сохранить штрихкод"
                        } finally {
                            barcodeSaving = false
                        }
                    }
                }) { Text("Сохранить") }
            },
        )
    }
    deletingBarcode?.takeUnless { codesLocked }?.let { code ->
        AppSheet(
            onDismissRequest = { deletingBarcode = null },
            containerColor = p.sheet,
            title = { SheetHeader("Удалить штрихкод?") },
            text = { Text("Код $code перестанет находить этот товар. Удаление передастся при синхронизации.", color = p.textSecondary) },
            confirmButton = {
                SheetActionButton(destructive = true, onClick = {
                    if (product != null) {
                        scope.launch {
                            val error = runCatching { catalog.removeBarcode(product.id, code) }
                                .getOrElse { "Не удалось удалить штрихкод" }
                            deletingBarcode = null
                            if (error != null) activity?.notifyUser(error)
                        }
                    } else {
                        val id = ownProduct?.id ?: return@SheetActionButton
                        viewModel.changeCustomBarcode(id, code, null) { error ->
                            deletingBarcode = null
                            if (error != null) activity?.notifyUser(error)
                        }
                    }
                }) { Text("Удалить") }
            },
        )
    }
    if (editingOwnDetails && ownProduct != null && !barcodeEditorOpen && !scanningBarcode && deletingBarcode == null) {
        val parsedPrice = if (ownPriceInput.isBlank()) null
            else com.mok.buylist.data.parsePriceKopecks(ownPriceInput)
        AppSheet(
            onDismissRequest = { if (!savingOwnDetails) editingOwnDetails = false },
            required = savingOwnDetails,
            hasUnsavedChanges = (!nameLocked && ownNameInput.trim() != ownProduct.name) ||
                (!unitLocked && ownWeighted != ownProduct.isWeighted) ||
                parsedPrice != ownProduct.estimatedPriceKopecks || (ownPriceInput.isNotBlank() && parsedPrice == null),
            containerColor = p.sheet,
            title = { SheetHeader("Редактировать товар") }, minBodyHeight = 480.dp,
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SheetTextField(if (nameLocked) ownProduct.name else ownNameInput,
                        { ownNameInput = it; ownDetailsError = null }, "Название товара", readOnly = nameLocked)
                    SheetTextField(barcodes.firstOrNull().orEmpty(), {}, "Штрихкод", readOnly = true, placeholder = "Не указан")
                    if (unitLocked) CompactProductLine("Тип товара", if (ownProduct.isWeighted) "Весовой" else "Штучный")
                    else ProductUnitSelector(if (ownWeighted) 1 else 0, { ownWeighted = it == 1 })
                    if (nameLocked || unitLocked) Text("Исправленные администратором поля можно изменить в администрировании. Цена доступна для редактирования.",
                        color = p.textSecondary, style = UiTextStyles.bodySmall)
                    SheetTextField(ownPriceInput,
                        { ownPriceInput = it; ownDetailsError = null }, if (if (unitLocked) ownProduct.isWeighted else ownWeighted) "Ориентировочная цена за кг, ₽" else "Ориентировочная цена, ₽",
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    SheetFormError(ownDetailsError)
                }
            },
            confirmButton = {
                SheetSaveAction(
                    valid = (nameLocked || ownNameInput.isNotBlank() && ownNameInput.length <= 200) &&
                        (ownPriceInput.isBlank() || parsedPrice != null),
                    busy = savingOwnDetails, onSave = {
                        savingOwnDetails = true
                        viewModel.updateCustomProductDetails(
                            ownProduct.id, if (nameLocked) ownProduct.name else ownNameInput, parsedPrice,
                            if (unitLocked) ownProduct.isWeighted else ownWeighted
                        ) { error ->
                            savingOwnDetails = false
                            if (error == null) editingOwnDetails = false
                            else ownDetailsError = error
                        }
                    },
                )
            },
        )
    }
    if (editingStoreLink) {
        val price = if (linkedPrice.isBlank()) null
            else com.mok.buylist.data.parsePriceKopecks(linkedPrice)
        AppSheet(
            onDismissRequest = { if (!savingLink) { editingStoreLink = false; initialLink = null } },
            required = savingLink,
            hasUnsavedChanges = initialLink?.let { it != (linkedStore?.id to linkedPrice) } ?: (linkedStore != null || linkedPrice.isNotBlank()),
            containerColor = p.sheet,
            title = { SheetHeader("Цена и магазин") }, minBodyHeight = 430.dp,
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(product?.name ?: ownProduct?.name.orEmpty(), color = p.text, style = UiTextStyles.receiptTitle)
                    SheetTextField(linkedPrice, { linkedPrice = it; linkError = null }, "Цена, ₽", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    StoreSelectField(
                        stores,
                        linkedStore,
                        onSelected = { linkedStore = it; linkError = null },
                        onCreate = viewModel::createStore,
                    )
                    if (linkedStore?.id == com.mok.buylist.data.lentaStoreId()) Text("Очистите цену, чтобы снова использовать каталог.", color = p.textSecondary, style = UiTextStyles.caption)
                    SheetFormError(linkError)
                }
            },
            confirmButton = {
                SheetSaveAction(
                    valid = linkedStore != null && (linkedPrice.isBlank() || price != null),
                    busy = savingLink,
                    onSave = {
                        val shop = linkedStore ?: return@SheetSaveAction
                        savingLink = true
                        viewModel.saveStoreProduct(shop.id, productKey, price) { message ->
                            savingLink = false
                            if (message == null) editingStoreLink = false
                            else linkError = message
                        }
                    },
                )
            },
        )
    }
    pendingLinkRemoval?.let { shopId ->
        AppSheet(
            onDismissRequest = { pendingLinkRemoval = null },
            containerColor = p.sheet,
            title = { SheetHeader("Убрать товар из магазина?") },
            text = { Text("Покупки останутся в истории.", color = p.textSecondary) },
            confirmButton = {
                SheetActionButton(destructive = true, onClick = {
                    val actualKey = storeLinks.firstOrNull { link ->
                        link.storeId == shopId && !link.deleted &&
                            (identities[link.productKey] ?: link.productKey) == sharedKey
                    }?.productKey ?: productKey
                    viewModel.removeStoreProduct(shopId, actualKey) { result ->
                        pendingLinkRemoval = null
                        if (result != null) activity?.notifyUser(result)
                    }
                }) { Text("Убрать") }
            },
        )
    }
    if (deleteOwnPending && ownProduct != null) {
        AppSheet(onDismissRequest = { deleteOwnPending = false }, containerColor = p.sheet,
            title = { SheetHeader("Удалить товар?") }, minBodyHeight = 230.dp,
            text = { Text("Карточка исчезнет из каталога. Уже купленные товары и их цены сохранятся.", color = p.textSecondary) },
            confirmButton = {
                SheetActionButton(destructive = true, onClick = {
                    viewModel.deleteCustomProduct(ownProduct.id) { deleted ->
                        if (deleted) { deleteOwnPending = false; onBack() }
                    }
                }) { Text("Удалить") }
            })
    }
    editingPurchase?.let { row ->
        val weighted = row.weightGrams != null
        var amountText by remember(row.id) { mutableStateOf(if (weighted)
            BigDecimal.valueOf(row.weightGrams.toLong(), 3).stripTrailingZeros().toPlainString()
            else row.quantity.toString()) }
        val quantity = if (weighted) null else amountText.toIntOrNull()?.takeIf { it in 1..999 }
        val grams = if (weighted && amountText.isNotBlank()) com.mok.buylist.data.parseWeightGrams(amountText) else null
        val validAmount = if (weighted) grams != null else quantity != null
        val parsed = if (purchasePrice.isBlank()) null
            else com.mok.buylist.data.parsePriceKopecks(purchasePrice)
        val fixedLenta = row.productKey.startsWith("lenta:") &&
            row.storeId == com.mok.buylist.data.lentaStoreId()
        val eventProduct = products.firstOrNull { "lenta:${it.id}" == row.productKey }
        AppSheet(
            onDismissRequest = { if (!savingPurchase) editingPurchase = null },
            required = savingPurchase,
            hasUnsavedChanges = parsed != row.unitPrice || (purchasePrice.isNotBlank() && parsed == null) ||
                (!fixedLenta && purchaseStore?.id.orEmpty() != row.storeId) ||
                (if (weighted) grams != row.weightGrams else quantity != row.quantity),
            containerColor = p.sheet,
            title = { SheetHeader("Редактировать покупку") }, minBodyHeight = 430.dp,
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(row.name, color = p.text, style = UiTextStyles.receiptTitle)
                    Text(formatter.format(Instant.ofEpochMilli(row.at).atZone(zone)), color = p.textSecondary, style = UiTextStyles.caption)
                    SheetTextField(amountText, { amountText = it; purchaseError = null },
                        if (weighted) "Вес, кг" else "Количество, шт.",
                        keyboardOptions = KeyboardOptions(keyboardType = if (weighted) KeyboardType.Decimal else KeyboardType.Number),
                        isError = !validAmount)
                    SheetTextField(purchasePrice, { purchasePrice = it; purchaseError = null; purchasePriceRevision++ },
                        if (row.weightGrams != null) "Цена за кг, ₽" else "Цена за единицу, ₽",
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        isError = purchasePrice.isNotBlank() && parsed == null)
                    Text("Укажите фактическую цену из чека. Цена каталога не изменится. Неуказанная цена не участвует в расходах.", color = p.textSecondary, style = UiTextStyles.caption)
                    if (fixedLenta) {
                        SheetFixedValue("Магазин", "Лента")
                    } else {
                            StoreSelectField(stores, purchaseStore, onSelected = { store ->
                                purchaseStore = store
                                purchaseError = null
                                val revision = ++purchasePriceRevision
                                if (store != null) viewModel.latestStorePrice(
                                    row.productKey, store.id, row.id
                                ) { known ->
                                    if (purchaseStore?.id == store.id &&
                                        purchasePriceRevision == revision && known != null)
                                        purchasePrice = BigDecimal.valueOf(known, 2)
                                            .stripTrailingZeros().toPlainString()
                                }
                            }, onCreate = viewModel::createStore)
                    }
                    SheetFormError(purchaseError)
                }
            },
            confirmButton = {
                SheetSaveAction(
                    valid = validAmount && (purchasePrice.isBlank() || parsed != null),
                    busy = savingPurchase, label = "Сохранить изменения", onSave = {
                        savingPurchase = true
                        viewModel.amendPurchase(row.id, parsed,
                            if (fixedLenta) "Лента" else purchaseStore?.name.orEmpty(),
                            quantity = quantity, weightGrams = grams
                        ) { error ->
                            savingPurchase = false
                            if (error == null) editingPurchase = null
                            else purchaseError = error
                        }
                    },
                )
            },
        )
    }
    val title = product?.name ?: ownProduct?.name ?: rows.firstOrNull()?.name ?: "Товар не найден"
    val back: () -> Unit = { if (detailTab != 0) detailTab = 0 else onBack() }
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().background(p.background)) {
        SubScreenHeader("О товаре", back, titleFontSize = 23.sp) {
            if (product != null) {
                FreshCutToolbarAction(R.drawable.ic_edit, "Изменить цену Ленты", {
                    linkedStore = stores.firstOrNull { it.id == com.mok.buylist.data.lentaStoreId() }
                    linkedPrice = shopPrices.firstOrNull { it.storeId == com.mok.buylist.data.lentaStoreId() }?.priceKopecks
                        ?.let { BigDecimal.valueOf(it, 2).stripTrailingZeros().toPlainString() }.orEmpty()
                    linkError = null; initialLink = linkedStore?.id to linkedPrice; editingStoreLink = true
                })
            }
                        if (ownProduct != null) {
                            Box {
                                IconButton(
                                    onClick = { ownDetailsMenuOpen = true },
                                    modifier = Modifier.semantics { contentDescription = "Действия с товаром" },
                                ) {
                                    Icon(painterResource(R.drawable.ic_more), contentDescription = null, tint = p.text, modifier = Modifier.size(24.dp))
                                }
                                AppDropdownMenu(
                                    expanded = ownDetailsMenuOpen,
                                    onDismissRequest = { ownDetailsMenuOpen = false },
                                ) {
                                    AppDropdownMenuItem(
                                        text = { Text("Редактировать товар") },
                                        leadingIcon = {
                                            Icon(painterResource(R.drawable.ic_edit),
                                                contentDescription = null)
                                        },
                                        onClick = {
                                            ownDetailsMenuOpen = false
                                            ownNameInput = ownProduct.name
                                            ownWeighted = ownProduct.isWeighted
                                            ownPriceInput = ownProduct.estimatedPriceKopecks?.let {
                                                BigDecimal.valueOf(it, 2).stripTrailingZeros().toPlainString()
                                            }.orEmpty()
                                            ownDetailsError = null
                                            editingOwnDetails = true
                                        },
                                    )
                                    AppDropdownMenuItem(
                                        text = { Text("Удалить товар", color = p.error) },
                                        leadingIcon = {
                                            Icon(painterResource(R.drawable.ic_trash),
                                                contentDescription = null, tint = p.text)
                                        },
                                        onClick = {
                                            ownDetailsMenuOpen = false
                                            deleteOwnPending = true
                                        },
                                    )
                                }
                            }
                        }
        }
        FreshCutTabs(listOf("Цены", "История"), detailTab.coerceIn(0, 1), { detailTab = it },
            Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        androidx.compose.runtime.key(detailTab) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                val current = product?.takeIf { it.address == address && address.isNotBlank() && it.channel == "locc" }
                val best = displayShopPrice(productKey, shopPrices)
                val cost = best?.priceKopecks?.let(::historyMoney)
                    ?: ownProduct?.estimatedPriceKopecks?.let(::historyMoney)
                    ?: current?.price?.takeIf { it.isNotBlank() && it != "null" }?.plus(" ₽")
                HistoryCard {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val stacked = maxWidth < 300.dp || LocalDensity.current.fontScale >= UiMetrics.stackedFontScale
                        val preview: @Composable () -> Unit = {
                            if (ownProduct != null) CustomProductImage(ownProduct.id, Modifier.size(64.dp))
                            else LentaImage(product?.image.orEmpty(), Modifier.size(64.dp))
                        }
                        val price: @Composable () -> Unit = {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(cost?.plus(if (ownProduct?.isWeighted == true) " /кг" else "") ?: "—",
                                    color = p.text, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold)
                                best?.let { Text(it.storeName, color = p.textSecondary, style = UiTextStyles.caption) }
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                preview()
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(title, color = p.text, fontSize = 18.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold)
                                    if (!stacked) price()
                                }
                            }
                            if (stacked) price()
                        }
                    }
                    if (!historyOpen) {
                        if (receiptChain != null) {
                            val searching = receiptRefresh?.second == "Загрузка"
                            FreshCutSecondaryButton(if (searching) "Поиск в каталоге…" else "Найти в каталоге магазина",
                                { viewModel.refreshReceiptProduct(displayKey) },
                                enabled = !searching && batchRefresh?.running != true)
                            receiptRefresh?.takeIf { it.first == displayKey && it.second != "Загрузка" }?.let {
                                Text(it.second, color = p.textSecondary, style = UiTextStyles.caption)
                            }
                        }
                        if (product != null || magnitArticle != null) {
                            val updating = if (product != null) refresh?.second == "Загрузка"
                                else magnitRefresh?.second == "Загрузка"
                            TextButton(
                                onClick = {
                                    if (product != null) viewModel.refreshPrice(product.id)
                                    else viewModel.refreshMagnitProduct(displayKey)
                                },
                                enabled = !updating && batchRefresh?.running != true,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(painterResource(R.drawable.ic_sync), null, Modifier.size(18.dp), tint = p.text)
                                Text(if (updating) "  Обновление…" else if (product != null && magnitArticle != null) "  Обновить информацию Ленты" else "  Обновить информацию", color = p.text)
                            }
                        }
                        CompactProductLine("Упаковка", product?.pack?.takeIf { it.isNotBlank() }
                            ?: if (ownProduct?.isWeighted == true) "Весовой товар" else "Штучный товар")
                        CompactProductLine("Последняя покупка", rows.firstOrNull()?.let {
                            DateTimeFormatter.ofPattern("dd.MM.yyyy").format(Instant.ofEpochMilli(it.at).atZone(zone))
                        } ?: "—")
                        if (product != null || ownProduct != null) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).clickable(role = Role.Button) { barcodeExpanded = !barcodeExpanded },
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(if (barcodes.size > 1) "Штрихкоды · ${barcodes.size}" else "Штрихкод",
                                    Modifier.weight(1f), color = p.textSecondary, style = UiTextStyles.bodySmall)
                                Text(barcodes.firstOrNull() ?: if (codesLocked) "Не указан" else "Добавить", color = p.text, style = UiTextStyles.bodySmall, fontWeight = FontWeight.Medium)
                                Icon(painterResource(R.drawable.ic_chevron_down), if (barcodeExpanded) "Свернуть" else "Раскрыть",
                                    Modifier.size(20.dp).then(if (barcodeExpanded) Modifier.rotate(180f) else Modifier), tint = p.textSecondary)
                            }
                            if (barcodeExpanded) {
                                barcodes.forEach { code ->
                                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(UiMetrics.nestedRadius)).background(p.field).padding(start = 12.dp),
                                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                        Text(code, Modifier.weight(1f), color = p.text, style = UiTextStyles.body)
                                        if (!codesLocked) {
                                            IconButton(onClick = { editingBarcode = code; barcodeInput = code; barcodeError = null; barcodeEditorOpen = true }) {
                                                Icon(painterResource(R.drawable.ic_edit), "Изменить $code", Modifier.size(20.dp), tint = p.text)
                                            }
                                            IconButton(onClick = { deletingBarcode = code }) {
                                                Icon(painterResource(R.drawable.ic_trash), "Удалить $code", Modifier.size(20.dp), tint = p.text)
                                            }
                                        }
                                    }
                                }
                                if (codesLocked) Text("Штрихкоды исправлены администратором", color = p.textSecondary, style = UiTextStyles.caption)
                                else FreshCutSecondaryButton("Добавить штрихкод", {
                                    editingBarcode = null; barcodeInput = ""; barcodeError = null; barcodeEditorOpen = true
                                })
                                if (ownProduct != null) CustomProductImageActions(ownProduct.id)
                            }
                        }
                    }
                }
            }
            if (detailTab == 0 && (product != null || ownProduct != null)) {
                item {
                    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        FreshCutSectionTitle("Магазины и цены", Modifier.weight(1f))
                        FreshCutToolbarAction(R.drawable.ic_plus, "Добавить магазин", {
                            linkedStore = null; linkedPrice = ""; linkError = null; initialLink = linkedStore?.id to linkedPrice; editingStoreLink = true
                        }, primary = true)
                    }
                }
                items(shopPrices, key = { "store:${it.storeId}" }) { shopPrice ->
                    val editable = true
                    val attached = storeLinks.any { !it.deleted && it.storeId == shopPrice.storeId &&
                        (identities[it.productKey] ?: it.productKey) == sharedKey }
                    val purchaseAt = rows.filter { it.storeId == shopPrice.storeId && it.unitPrice != null }.maxOfOrNull { it.at }
                    val date = purchaseAt?.let { formatter.format(Instant.ofEpochMilli(it).atZone(zone)) }
                    val priceLabel = if (shopPrice.source == ProductShopPriceSource.PURCHASE)
                        date?.let { "Покупка от $it" } ?: shopPrice.sourceLabel
                    else shopPrice.sourceLabel
                    var menu by remember { mutableStateOf(false) }
                    fun editPrice() {
                        linkedStore = stores.firstOrNull { it.id == shopPrice.storeId }
                        linkedPrice = shopPrice.priceKopecks?.let { BigDecimal.valueOf(it, 2).stripTrailingZeros().toPlainString() }.orEmpty()
                        linkError = null; initialLink = linkedStore?.id to linkedPrice; editingStoreLink = true
                    }
                    FreshCutListRow(R.drawable.ic_store, shopPrice.storeName,
                        priceLabel,
                        value = shopPrice.priceKopecks?.let(::historyMoney) ?: "—",
                        onClick = { if (editable) editPrice() },
                        trailing = if (editable) ({
                            Box {
                                FreshCutToolbarAction(R.drawable.ic_more, "Действия", { menu = true },
                                    quiet = true, tint = p.textSecondary, iconSize = 20.dp)
                                AppDropdownMenu(menu, { menu = false }) {
                                    if (product != null && shopPrice.storeId == com.mok.buylist.data.lentaStoreId())
                                        AppDropdownMenuItem(text = { Text("Обновить цену") }, enabled = refresh?.second != "Загрузка" && batchRefresh?.running != true,
                                            onClick = { menu = false; viewModel.refreshPrice(product.id) })
                                    if (magnitArticle != null && com.mok.buylist.data.nameKeyOf(shopPrice.storeName) == com.mok.buylist.data.nameKeyOf("Магнит"))
                                        AppDropdownMenuItem(text = { Text("Обновить цену") }, enabled = magnitRefresh?.second != "Загрузка" && batchRefresh?.running != true,
                                            onClick = { menu = false; viewModel.refreshMagnitProduct(displayKey) })
                                    AppDropdownMenuItem(text = { Text("Изменить цену") }, onClick = { menu = false; editPrice() })
                                    if (shopPrice.manual && shopPrice.storeId == com.mok.buylist.data.lentaStoreId()) AppDropdownMenuItem(text = { Text("Сбросить ручную цену") }, onClick = {
                                        menu = false; viewModel.saveStoreProduct(shopPrice.storeId, productKey, null) { error -> activity?.notifyUser(error ?: "Ручная цена сброшена") }
                                    })
                                    if (attached && !(shopPrice.storeId == com.mok.buylist.data.lentaStoreId() && product != null)) AppDropdownMenuItem(text = { Text("Убрать из магазина", color = p.error) },
                                        onClick = { menu = false; pendingLinkRemoval = shopPrice.storeId })
                                }
                            }
                        }) else null)
                }
            }
            if (historyOpen) item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Походов" to closedTripCount(rows).toString(), "Интервал" to (interval?.let { "$it дн." } ?: "—")).forEach { (label, value) ->
                        AppMetricCard(label, value, modifier = Modifier.weight(1f),
                            valueStyle = UiTextStyles.summaryValue, gap = UiMetrics.tightGap, valueMaxLines = Int.MAX_VALUE)
                    }
                }
            }
            if (detailTab == 0) item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    FreshCutSectionTitle("Динамика цен", Modifier.weight(1f))
                    FreshCutFilterAction(onClick = { priceFiltersOpen = true })
                }
                HistoryCard {
                    Text("${pricePeriod.title} · ${storeLabel(priceStoreFilter)} · ${if (effectiveUnit == "kg") "за кг" else "за шт."}",
                        color = p.textSecondary, style = UiTextStyles.caption)
                    if (!pointsCalculation.isReady) {
                        FreshCutLoading("Загружаем цены…", Modifier.fillMaxWidth().height(104.dp))
                    } else if (points.isEmpty()) {
                        Text(stringResource(R.string.stats_no_prices_title), color = p.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(stringResource(R.string.empty_period_description), color = p.textSecondary, style = UiTextStyles.bodySmall)
                    } else PriceChart(points, zone, ::storeLabel)
                }
            }
            if (historyOpen) {
                item { FreshCutSectionTitle("Покупки") }
                if (!rowsCalculation.isReady) item {
                    FreshCutLoading("Загружаем покупки…", Modifier.fillMaxWidth().height(104.dp))
                } else if (rows.isEmpty()) item {
                    FreshCutEmptyState(R.drawable.ic_history, stringResource(R.string.empty_purchases_title),
                        description = stringResource(R.string.empty_purchases_description), fillAvailable = false)
                }
                rows.take(historyCount).groupBy { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }.forEach { (day, dayRows) ->
                    item(key = "day:$day") {
                        Text(day.format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.forLanguageTag("ru-RU"))),
                            color = p.textSecondary, style = UiTextStyles.captionStrong)
                    }
                    items(dayRows, key = { "event:${it.id}" }) { row ->
                        val shop = stores.firstOrNull { it.id == row.storeId }?.name ?: "Без магазина"
                        val amount = row.weightGrams?.let { BigDecimal.valueOf(it.toLong(), 3).stripTrailingZeros().toPlainString() + " кг" } ?: "${row.quantity} шт."
                        HistoryCard {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(shop, color = p.text, style = UiTextStyles.compactTitle)
                                    Text(listOfNotNull(DateTimeFormatter.ofPattern("HH:mm").format(Instant.ofEpochMilli(row.at).atZone(zone)), buyers[row.buyer]).joinToString(" · "),
                                        color = p.textSecondary, style = UiTextStyles.caption)
                                }
                                Text(row.total?.let(::historyMoney) ?: "—", color = p.text, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                                IconButton(onClick = {
                                    editingPurchase = row
                                    purchasePrice = row.unitPrice?.let { BigDecimal.valueOf(it, 2).stripTrailingZeros().toPlainString() }.orEmpty()
                                    purchaseStore = stores.firstOrNull { it.id == row.storeId }; purchaseError = null
                                }) { Icon(painterResource(R.drawable.ic_edit), "Изменить покупку", Modifier.size(20.dp), tint = p.text) }
                            }
                            Text("$amount · ${row.unitPrice?.let(::historyMoney) ?: "—"}" + if (row.impulsive) " · Вне списка" else "",
                                color = p.textSecondary, style = UiTextStyles.bodySmall)
                            if (row.trip != "active") TextButton(onClick = { openedTrip = row.trip }) { Text("Открыть список", color = p.text) }
                        }
                    }
                }
                if (historyCount < rows.size) item { FreshCutSecondaryButton("Показать ещё", { historyCount += 5 }) }
                val storePrices = rows.filter { it.unitPrice != null }.groupBy { it.storeId }
                if (storePrices.isNotEmpty()) item {
                    HistoryCard {
                        Row(Modifier.fillMaxWidth().clickable { historyStoresExpanded = !historyStoresExpanded }, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text("Цены прошлых покупок", Modifier.weight(1f), color = p.text, style = UiTextStyles.compactTitle)
                            Icon(painterResource(R.drawable.ic_chevron_down), if (historyStoresExpanded) "Свернуть" else "Раскрыть", Modifier.size(20.dp).rotate(if (historyStoresExpanded) 180f else 0f), tint = p.text)
                        }
                        if (historyStoresExpanded) storePrices.forEach { (id, purchases) ->
                            val latest = purchases.maxBy { it.at }
                            CompactProductLine(stores.firstOrNull { it.id == id }?.name ?: "Без магазина", latest.unitPrice?.let(::historyMoney) ?: "—")
                        }
                    }
                }
                val trips = rows.filter { it.trip != "active" }.distinctBy { it.trip }
                if (trips.isNotEmpty()) item {
                    HistoryCard {
                        Row(Modifier.fillMaxWidth().clickable { historyTripsExpanded = !historyTripsExpanded }, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text("Походы с товаром · ${trips.size}", Modifier.weight(1f), color = p.text, style = UiTextStyles.compactTitle)
                            Icon(painterResource(R.drawable.ic_chevron_down), if (historyTripsExpanded) "Свернуть" else "Раскрыть", Modifier.size(20.dp).rotate(if (historyTripsExpanded) 180f else 0f), tint = p.text)
                        }
                        if (historyTripsExpanded) {
                            trips.take(tripCount).forEach { row ->
                                TextButton(onClick = { openedTrip = row.trip }) { Text(formatter.format(Instant.ofEpochMilli(row.at).atZone(zone)), color = p.text) }
                            }
                            if (tripCount < trips.size) FreshCutSecondaryButton("Показать ещё", { tripCount += 5 })
                        }
                    }
                }
            }
        }
        }
        if (detailTab == 0 && (ownProduct != null || product != null)) Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            SheetActionButton(onClick = {
                if (ownProduct != null) viewModel.addCustomProduct(ownProduct) { added ->
                    activity?.notifyUser(if (added) "Добавлено в список" else "Уже в списке")
                } else if (product != null) viewModel.addProduct(product) { added ->
                    activity?.notifyUser(if (added) "Добавлено в список" else "Уже в списке")
                }
            }) { Text("Добавить в список", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
        }
        navigation()
    }
}

@Composable
private fun CompactProductLine(label: String, value: String) {
    FreshCutDetailLine(label, value, compact = true)
}

@Composable
private fun HistoryCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    AppCard(modifier = modifier, radius = UiMetrics.featureCardRadius, gap = UiMetrics.compactGap, content = content)
}
