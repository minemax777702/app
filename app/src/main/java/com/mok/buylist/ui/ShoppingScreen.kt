package com.mok.buylist.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.appwidget.updateAll
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mok.buylist.R
import com.mok.buylist.lentaCatalog
import com.mok.buylist.data.LentaProduct
import com.mok.buylist.data.nameKeyOf
import com.mok.buylist.themeSettings
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.ui.theme.Motion
import com.mok.buylist.ui.theme.ThemeMode
import com.mok.buylist.widget.ShoppingWidget
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ShoppingScreen(viewModel: ShoppingViewModel = viewModel(), initialDestination: String = "LIST",
    onDestinationChange: (String) -> Unit = {}, listName: String = "Личный список",
    groupName: String? = null, listContext: String = listName, listPicker: @Composable () -> Unit = {},
    profilePage: androidx.compose.runtime.MutableState<String>? = null) {
    val context = LocalContext.current
    val themeSettings = context.themeSettings
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()

    val rows by viewModel.rows.collectAsStateWithLifecycle()
    val customProducts by viewModel.customProducts.collectAsStateWithLifecycle()
    val customBarcodes by viewModel.customBarcodes.collectAsStateWithLifecycle()
    val stores by viewModel.stores.collectAsStateWithLifecycle()
    val plannedStores by viewModel.plannedStores.collectAsStateWithLifecycle()
    val customStoreRequest by viewModel.customStoreRequest.collectAsStateWithLifecycle()
    val storeLinks by viewModel.storeProducts.collectAsStateWithLifecycle()
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    val totals by viewModel.totals.collectAsStateWithLifecycle()
    val refresh by viewModel.priceRefresh.collectAsStateWithLifecycle()
    val activity = androidx.activity.compose.LocalActivity.current as? MainActivity
    val cloud = (context.applicationContext as com.mok.buylist.ShoppingApp).cloud
    LaunchedEffect(refresh) {
        val result = refresh?.second
        if (result != null && result != "Загрузка") {
            activity?.notifyUser(result)
            viewModel.priceRefresh.value = null
        }
    }
    val magnitRefresh by viewModel.magnitPriceRefresh.collectAsStateWithLifecycle()
    LaunchedEffect(magnitRefresh) {
        val result = magnitRefresh?.second
        if (result != null && result != "Загрузка") {
            activity?.notifyUser(result)
            viewModel.magnitPriceRefresh.value = null
        }
    }
    val batch by viewModel.batchPriceRefresh.collectAsStateWithLifecycle()
    LaunchedEffect(batch) {
        val result = batch
        if (result != null && !result.running) {
            activity?.notifyUser(result.summary())
            viewModel.batchPriceRefresh.value = null
        }
    }
    val archive by viewModel.archive.collectAsStateWithLifecycle()
    val bought by viewModel.bought.collectAsStateWithLifecycle()
    val canFinish by viewModel.canFinish.collectAsStateWithLifecycle()
    val finishEnabled by viewModel.finishEnabled.collectAsStateWithLifecycle()
    val profile by viewModel.profile.collectAsStateWithLifecycle()
    val users by viewModel.users.collectAsStateWithLifecycle()
    val appMode by themeSettings.app.collectAsStateWithLifecycle()
    val widgetMode by themeSettings.widget.collectAsStateWithLifecycle()
    val lentaProducts by viewModel.lenta.products.collectAsStateWithLifecycle()
    val lentaAddress by viewModel.lenta.address.collectAsStateWithLifecycle()
    val lentaById = remember(lentaProducts) { lentaProducts.associateBy { it.id } }
    val lentaBarcodes by viewModel.lenta.barcodeRows.collectAsStateWithLifecycle()
    val catalogRedirects by viewModel.catalogRedirects.collectAsStateWithLifecycle()
    val sharedIdentities by viewModel.catalogIdentities.collectAsStateWithLifecycle()
    val magnitOffers by viewModel.magnitOffers.collectAsStateWithLifecycle()
    // Quantity, undo and planned-store changes do not rebuild the complete
    // historical purchase and catalog indexes. Scope the retained results to
    // this ViewModel so another workspace never sees its previous prices.
    val purchaseCalculation = catalogComputation(emptyList<ExpensePurchase>(), archive, bought, resetKey = viewModel) {
        expensePurchases(archive, bought)
    }
    val purchases by purchaseCalculation
    val priceCalculation = catalogComputation(ProductShopPriceIndex(emptyList(), emptyList(), emptyList()),
        stores, storeLinks, purchases, sharedIdentities, lentaProducts, lentaAddress, magnitOffers, customProducts,
        resetKey = viewModel, ready = purchaseCalculation.isReady) {
        ProductShopPriceIndex(stores, storeLinks, purchases, sharedIdentities,
            lentaProducts, lentaAddress, magnitOffers, customProducts)
    }
    val priceIndex by priceCalculation
    val shopPricesByKey by catalogComputation(emptyMap<String, List<ProductShopPrice>>(),
        rows, priceIndex, plannedStores, catalogRedirects, resetKey = viewModel, ready = priceCalculation.isReady) {
            rows.orEmpty().mapNotNull { row ->
                val key = when {
                    row.item.customProductId.isNotBlank() -> "custom:${row.item.customProductId}"
                    row.item.productId > 0 -> "lenta:${row.item.productId}"
                    else -> return@mapNotNull null
                }
                val store = plannedStores[row.item.id]?.let {
                    catalogRedirects["store:$it"]?.removePrefix("store:") ?: it
                }
                val prices = priceIndex.prices(key, store)
                val saved = row.item.plannedPriceKopecks
                val savedStore = row.item.plannedPriceStoreId
                val fallback = if (saved != null && savedStore.isNotBlank() && (store == null || store == savedStore) &&
                    prices.none { it.storeId == savedStore && it.priceKopecks != null }) {
                    prices.filterNot { it.storeId == savedStore } + ProductShopPrice(savedStore,
                        stores.firstOrNull { it.id == savedStore }?.name ?: if (savedStore == com.mok.buylist.data.lentaStoreId()) "Лента" else "Магазин",
                        saved, source = ProductShopPriceSource.SAVED)
                } else prices
                row.item.id to fallback
            }.toMap()
    }

    var showAdd by rememberSaveable { mutableStateOf(false) }
    var scanPurchase by remember { mutableStateOf(false) }
    var scanLookup by remember { mutableStateOf<String?>(null) }
    var pendingWeight by remember { mutableStateOf<Pair<String, LentaProduct>?>(null) }
    var showTheme by rememberSaveable { mutableStateOf(false) }
    var showArchive by rememberSaveable { mutableStateOf(initialDestination == "ARCHIVE") }
    var showStats by rememberSaveable { mutableStateOf(initialDestination == "STATS") }
    var showExpenses by rememberSaveable { mutableStateOf(initialDestination == "EXPENSES") }
    var showSettings by rememberSaveable { mutableStateOf(initialDestination == "CATALOG" || initialDestination == "PROFILE") }
    var settingsTab by rememberSaveable { mutableIntStateOf(if(initialDestination == "PROFILE") 1 else 0) }
    var addressRequest by rememberSaveable { mutableIntStateOf(0) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var detailsRow by remember { mutableStateOf<ListRow?>(null) }
    var replacementItem by remember { mutableStateOf<com.mok.buylist.data.ShoppingItem?>(null) }
    var weightItem by remember { mutableStateOf<com.mok.buylist.data.ShoppingItem?>(null) }
    var pendingPurchase by remember { mutableStateOf<com.mok.buylist.data.ShoppingItem?>(null) }
    var scannedCustom by remember { mutableStateOf<com.mok.buylist.data.CustomProduct?>(null) }

    var showNotifications by rememberSaveable { mutableStateOf(false) }
    val actions by viewModel.actions.collectAsStateWithLifecycle()
    val visibleRows = remember(rows) { rows?.filter { it.state == RowState.ACTIVE } }
    val allPurchased = progress.total > 0 && progress.bought == progress.total

    var statsFromArchive by rememberSaveable { mutableStateOf(false) }
    fun navigate(destination: FreshCutDestination, fromArchive: Boolean = false) {
        statsFromArchive = destination == FreshCutDestination.STATS && fromArchive
        showNotifications = false
        showArchive = destination == FreshCutDestination.ARCHIVE
        showStats = destination == FreshCutDestination.STATS
        showExpenses = destination == FreshCutDestination.EXPENSES
        showSettings = destination == FreshCutDestination.CATALOG || destination == FreshCutDestination.PROFILE
        if (destination == FreshCutDestination.CATALOG) settingsTab = 0
        if (destination == FreshCutDestination.PROFILE) settingsTab = 1
    }

    val destination = when {
        showSettings -> if (settingsTab == 0) FreshCutDestination.CATALOG else FreshCutDestination.PROFILE
        showArchive -> FreshCutDestination.ARCHIVE
        showStats -> FreshCutDestination.STATS
        showExpenses -> FreshCutDestination.EXPENSES
        else -> FreshCutDestination.LIST
    }
    LaunchedEffect(destination) { onDestinationChange(destination.name) }
    val screenStates = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val shoppingListState = rememberLazyListState()
    var rootReset by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize().background(p.background)) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            androidx.compose.runtime.key(rootReset) { when (destination) {
                FreshCutDestination.LIST -> screenStates.SaveableStateProvider("list") {
        if (showNotifications) {
            BackHandler { showNotifications = false }
            val availableUndoIds by viewModel.availableUndoIds.collectAsStateWithLifecycle()
            NotificationsScreen(actions, availableUndoIds, onBack = { showNotifications = false },
                onUndo = viewModel::undoAction, onDismiss = viewModel::dismissNotification,
                onClearAll = viewModel::clearAllNotifications)
        } else Column(Modifier.fillMaxSize()) {
            ShoppingListHeader(
                progress = progress,
                totals = totals,
                listName = listName,
                groupName = groupName,
                listPicker = listPicker,
                themeEnabled = !showSettings && !showArchive && !showStats && profile != null && !renaming,
                // Быстрое переключение меняет и приложение, и виджет; раздельный выбор — в настройках темы.
                onToggleTheme = {
                    val next = if (p.isDark) ThemeMode.LIGHT else ThemeMode.DARK
                    themeSettings.setApp(next)
                    themeSettings.setWidget(next)
                    scope.launch { ShoppingWidget().updateAll(context) }
                },
                onNotifications = { showNotifications = true },
                canFinish = canFinish && finishEnabled,
                onFinish = viewModel::finishTrip,
                onClear = viewModel::clearList,
            )
            // A single viewport owns the list and its scroll state. Do not crossfade
            // two layouts reading the same mutable rows when the last item disappears.
            Box(Modifier.weight(1f).fillMaxWidth()) {
                val list = visibleRows
                val empty = list?.isEmpty()
                when {
                    empty == null -> FreshCutLoading("Загружаем список…", Modifier.fillMaxSize())
                    empty && allPurchased -> Column(
                        Modifier.fillMaxSize().padding(horizontal = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                    ) {
                        Box(Modifier.size(64.dp).background(p.field, RoundedCornerShape(UiMetrics.heroIconRadius)),
                            contentAlignment = Alignment.Center) {
                            Icon(painterResource(R.drawable.ic_check), contentDescription = null,
                                tint = p.text, modifier = Modifier.size(24.dp))
                        }
                        Text("Все товары куплены", color = p.text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                        Text("В активном списке ничего не осталось.", color = p.textSecondary, fontSize = 14.sp)
                    }
                    empty -> EmptyState(Modifier.fillMaxSize())
                    else -> LazyColumn(
                        Modifier.fillMaxSize(),
                        state = shoppingListState,
                        overscrollEffect = null,
                        contentPadding = PaddingValues(
                            start = 20.dp,
                            end = 20.dp,
                            top = 8.dp,
                            bottom = 8.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(list, key = { it.item.id }, contentType = { "row" }) { row ->
                            ShoppingItemRow(
                                row = row,
                                product = lentaById[row.item.productId],
                                shopPrices = shopPricesByKey[row.item.id].orEmpty(),
                                plannedStoreId = plannedStores[row.item.id]?.let { catalogRedirects["store:$it"]?.removePrefix("store:") ?: it },
                                ownEstimate = customProducts.firstOrNull { it.id == row.item.customProductId }?.estimatedPriceKopecks,
                                address = lentaAddress,
                                onQuantity = { viewModel.setQuantity(row.item, it) },
                                canEditWeight = canEditPurchaseWeight(
                                    lentaById[row.item.productId]?.isWeighted
                                        ?: customProducts.firstOrNull { it.id == row.item.customProductId }?.isWeighted,
                                    lentaById[row.item.productId]?.pack.orEmpty(), row.item.name),
                                onWeight = { weightItem = row.item },
                                onBuy = {
                                    val offers = shopPricesByKey[row.item.id].orEmpty()
                                    val single = offers.singleOrNull()
                                    if (row.item.productId > 0 && row.item.weightGrams == null &&
                                        lentaById[row.item.productId]?.isWeighted != true &&
                                        single != null && single.storeId == com.mok.buylist.data.lentaStoreId() &&
                                        single.priceKopecks != null &&
                                        (plannedStores[row.item.id] == null || plannedStores[row.item.id] == single.storeId)) {
                                        viewModel.buy(row.item, single.priceKopecks, single.storeName)
                                    } else pendingPurchase = row.item
                                },
                                onUndo = { viewModel.restore(row.item) },
                                onRemove = { viewModel.remove(row.item) },
                                onDetails = { detailsRow = row },
                                // Animate visibility, not placement: keep the scroll anchor stable.
                                modifier = Modifier.animateItem(
                                    fadeInSpec = Motion.smooth(),
                                    placementSpec = null,
                                    fadeOutSpec = Motion.smooth(Motion.Quick),
                                ),
                            )
                        }
                    }
                }
            }

            ShoppingQuickActions(
                allPurchased = allPurchased,
                finishEnabled = finishEnabled,
                onFinish = viewModel::finishTrip,
                onAdd = { showAdd = true },
                onScan = { scanPurchase = true },
            )
        }
                }
                FreshCutDestination.ARCHIVE -> screenStates.SaveableStateProvider("archive") {
            BackHandler { showArchive = false }
            ArchiveScreen(
                archive = archive,
                onBack = { showArchive = false },
                onOpenStats = { navigate(FreshCutDestination.STATS, fromArchive = true) },
                onRepeat = { names, quantities, events ->
                    viewModel.repeatArchived(names, quantities, events) { result ->
                        showArchive = false
                        activity?.notifyUser(
                            if (result.skipped == 0) "Добавлено товаров: ${result.added}"
                            else "Добавлено: ${result.added}, пропущено: ${result.skipped}"
                        )
                    }
                },
                onDelete = viewModel::deleteArchived,
                users = users,
                meId = profile?.id.orEmpty(),
                viewModel = viewModel,
                listContext = listContext,
                listPicker = listPicker,
            )
        }

                FreshCutDestination.CATALOG, FreshCutDestination.PROFILE -> screenStates.SaveableStateProvider(destination.name) {
            BackHandler { showSettings = false }
            SettingsScreen(
                tab = settingsTab,
                onTab = { settingsTab = it },
                onBack = { showSettings = false },
                profile = profile,
                onRename = { renaming = true },
                onOpenTheme = { showTheme = true },
                addressRequest = addressRequest,
                onAdd = { product -> viewModel.addProduct(product) { added -> activity?.notifyUser(if (added) "Добавлено в список" else "Уже в списке") } },
                viewModel = viewModel,
                archive = archive,
                bought = bought,
                users = users,
                listContext = listContext,
                listPicker = listPicker,
                profilePage = profilePage,
                onOpenStats = { navigate(FreshCutDestination.STATS) },
            )
        }

                FreshCutDestination.EXPENSES -> screenStates.SaveableStateProvider("expenses") {
                    BackHandler { navigate(FreshCutDestination.LIST) }
                    ExpenseLedgerScreen(cloud)
                }
                FreshCutDestination.STATS -> screenStates.SaveableStateProvider("stats") {
            val backFromStats: () -> Unit = { navigate(if (statsFromArchive) FreshCutDestination.ARCHIVE else FreshCutDestination.PROFILE) }
            BackHandler(onBack = backFromStats)
            StatsScreen(
                archive = archive,
                bought = bought,
                users = users,
                meId = profile?.id.orEmpty(),
                onBack = backFromStats,
                viewModel = viewModel,
                listContext = listContext,
                listPicker = listPicker,
            )
        }
            } }
        }
        val activeNavigation = if (destination == FreshCutDestination.STATS)
            if (statsFromArchive) FreshCutDestination.ARCHIVE else FreshCutDestination.PROFILE else destination
        FreshCutNavigation(activeNavigation, { target ->
            if (target == destination) {
                when (target) {
                    FreshCutDestination.LIST -> { showNotifications = false; scope.launch { shoppingListState.scrollToItem(0) } }
                    FreshCutDestination.ARCHIVE -> screenStates.removeState("archive")
                    FreshCutDestination.STATS -> screenStates.removeState("stats")
                    FreshCutDestination.EXPENSES -> screenStates.removeState("expenses")
                    else -> { screenStates.removeState(target.name); if (target == FreshCutDestination.PROFILE) profilePage?.value = "profile" }
                }
                rootReset++
            }
            navigate(target)
        },
            Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 6.dp))
    }

    if (renaming) {
        ProfileDialog(
            initialName = profile?.name.orEmpty(),
            required = false,
            onSave = { name ->
                viewModel.saveProfile(name)
                renaming = false
            },
            onDismiss = { renaming = false },
        )
    }

    if (showAdd) {
        AddItemSheet(
            viewModel = viewModel,
            onQueryChange = {},
            onAdd = viewModel::addProduct,
            onAddMagnit = { product, result -> viewModel.importMagnitProduct(product, true) { _, added, issue -> result(added, issue) } },
            customProducts = customProducts,
            customBarcodes = customBarcodes,
            onAddCustom = viewModel::addCustomProduct,
            onCreateCustom = viewModel::addManualProduct,
            onDismiss = { showAdd = false },
        )
    }
    customStoreRequest?.let { request ->
        AppSheet(onDismissRequest = viewModel::cancelCustomStore, containerColor = p.sheet,
            title = { SheetHeader("Выбрать магазин") }, text = {
                Text(request.name, color = p.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    request.prices.forEach { option ->
                        FreshCutListRow(R.drawable.ic_store, option.storeName,
                            value = option.priceKopecks?.let { formatUiMoney(it) } ?: "—",
                            showChevron = false, onClick = { viewModel.confirmCustomStore(option.storeId) })
                    }
                }
            }, confirmButton = {
                SheetActionButton(onClick = { viewModel.confirmCustomStore(null) }) { Text("Без выбора магазина") }
            })
    }
    pendingPurchase?.let { item ->
        val key = "custom:${item.customProductId}"
        val ownProduct = customProducts.firstOrNull { "custom:${it.id}" == (catalogRedirects[key] ?: key) }
        val preferred = displayShopPrice(
            if (item.productId > 0) "lenta:${item.productId}" else "custom:${item.customProductId}",
            shopPricesByKey[item.id].orEmpty(), plannedStores[item.id]?.let { catalogRedirects["store:$it"]?.removePrefix("store:") ?: it })
        val suggestedPrice = preferred?.priceKopecks ?: ownProduct?.estimatedPriceKopecks
            ?.takeIf { preferred == null && plannedStores[item.id] == null }
        val isWeighted = ownProduct?.isWeighted == true || item.weightGrams != null || lentaById[item.productId]?.isWeighted == true
        var price by remember(item.id) {
            mutableStateOf(suggestedPrice?.let {
                java.math.BigDecimal.valueOf(it, 2).stripTrailingZeros().toPlainString()
            }.orEmpty())
        }
        var selectedStore by remember(item.id) { mutableStateOf(stores.firstOrNull { !it.deleted && it.id == preferred?.storeId }) }
        var priceRevision by remember(item.id) { mutableIntStateOf(0) }
        var priceLoading by remember(item.id) { mutableStateOf(false) }
        var weightText by remember(item.id) {
            mutableStateOf(java.math.BigDecimal.valueOf(
                (item.weightGrams ?: 1000).toLong(), 3).stripTrailingZeros().toPlainString())
        }
        val weightGrams = if (isWeighted)
            com.mok.buylist.data.parseWeightGrams(weightText) else null
        val priceValue = com.mok.buylist.data.parsePriceKopecks(price)
        AppSheet(
            onDismissRequest = { pendingPurchase = null },
            containerColor = p.sheet,
            title = { SheetHeader("Отметить покупку") },
            minBodyHeight = 430.dp,
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(item.name, color = p.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    if (isWeighted) SheetTextField(
                        weightText, { weightText = it }, "Вес, кг",
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
                    SheetTextField(price, { price = it; priceRevision++; priceLoading = false },
                        if (isWeighted) "Цена за кг, ₽" else "Цена за единицу, ₽",
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
                    StoreSelectField(stores, selectedStore, onSelected = { store ->
                        selectedStore = store
                        price = ""
                        val revision = ++priceRevision
                        val productKey = when {
                            item.customProductId.isNotBlank() -> "custom:${item.customProductId}"
                            item.productId > 0 -> "lenta:${item.productId}"
                            else -> ""
                        }
                        priceLoading = store != null && productKey.isNotBlank()
                        if (store != null && productKey.isNotBlank()) viewModel.latestStorePrice(productKey, store.id) { known ->
                            if (selectedStore?.id == store.id && priceRevision == revision) {
                                price = known?.let { java.math.BigDecimal.valueOf(it, 2).stripTrailingZeros().toPlainString() }.orEmpty()
                                priceLoading = false
                            }
                        }
                    }, onCreate = viewModel::createStore, allowUnspecified = item.productId <= 0)
                }
            },
            confirmButton = {
                SheetActionButton(enabled = !priceLoading && (price.isBlank() || priceValue != null) &&
                    (selectedStore == null && item.productId <= 0 || stores.any { !it.deleted && it.id == selectedStore?.id }) &&
                    (!isWeighted || weightGrams != null), onClick = {
                    viewModel.buy(item, priceValue, stores.firstOrNull { !it.deleted && it.id == selectedStore?.id }?.name.orEmpty(), weightGrams)
                    pendingPurchase = null
                }) { Text("Куплено") }
            },
        )
    }
    weightItem?.let { item ->
        var text by remember(item.id) { mutableStateOf(item.weightGrams?.let {
            java.math.BigDecimal.valueOf(it.toLong(), 3).stripTrailingZeros().toPlainString()
        }.orEmpty()) }
        val fixedWeight = lentaById[item.productId]?.isWeighted == true
        var byWeight by remember(item.id) { mutableStateOf(true) }
        val grams = com.mok.buylist.data.parseWeightGrams(text)
        AppSheet(onDismissRequest = { weightItem = null }, containerColor = p.sheet,
            hasUnsavedChanges = (if (byWeight) grams else null) != item.weightGrams,
            title = { SheetHeader("Количество") }, minBodyHeight = 320.dp,
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(item.name, color = p.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    if (!fixedWeight) FreshCutSegments(listOf("Килограммы", "Штуки"), if (byWeight) 0 else 1, { byWeight = it == 0 })
                    if (byWeight) SheetTextField(text, { text = it }, "Вес, кг",
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
                    else Text("Количество можно изменить кнопками в списке.", color = p.textSecondary, fontSize = 14.sp)
                }
            },
            confirmButton = { SheetActionButton(enabled = !byWeight || grams != null, onClick = {
                viewModel.setWeight(item, if (byWeight) grams else null); weightItem = null
            }) { Text("Сохранить") } })
    }
    if (scanPurchase) BarcodeScannerSheet(onDismiss = { scanPurchase = false }, onCode = { code ->
        scanPurchase = false
        val matches = lentaProducts.filter { viewModel.lenta.matchesBarcode(it, code) }
        val ownMatches = customProducts.filter { product ->
            !product.deleted && (
                customBarcodes.any { it.productId == product.id && !it.deleted &&
                    com.mok.buylist.sync.barcodeMatches(it.code, code) } ||
                (com.mok.buylist.sync.barcodeMatches(product.barcode, code) && customBarcodes.none {
                    it.productId == product.id && it.code == code && it.deleted })
            )
        }
        val customAlreadyPlanned = ownMatches.singleOrNull()?.let { custom ->
            rows?.any { it.item.customProductId == custom.id && it.state == RowState.ACTIVE }
        } == true
        scanLookup = null
        if (ownMatches.size == 1 && (matches.isEmpty() || customAlreadyPlanned || ownMatches.single().isWeighted)) {
            scannedCustom = ownMatches.single()
        } else if (matches.size == 1 && com.mok.buylist.sync.requiresScannedWeight(matches.single().isWeighted, code)) {
            pendingWeight = code to matches.single()
        } else if (matches.size == 1 && (matches.single().isWeighted == false ||
                code.startsWith("2999990") || !com.mok.buylist.sync.isVariableMeasureBarcode(code))) {
            pendingWeight = code to matches.single()
        } else scanLookup = code
    })
    scannedCustom?.let { product ->
        val productKey = "custom:${product.id}"
        val canonical = sharedIdentities[productKey] ?: productKey
        val planned = rows.orEmpty().firstOrNull { row ->
            val key = if (row.item.customProductId.isNotBlank()) "custom:${row.item.customProductId}" else "lenta:${row.item.productId}"
            row.state == RowState.ACTIVE && (sharedIdentities[key] ?: key) == canonical
        }?.item?.let { plannedStores[it.id] }?.let { catalogRedirects["store:$it"]?.removePrefix("store:") ?: it }
        val initial = displayShopPrice(productKey, priceIndex.prices(productKey, planned), planned)
        var price by remember(product.id) {
            mutableStateOf((initial?.priceKopecks ?: product.estimatedPriceKopecks.takeIf { initial == null })?.let {
                java.math.BigDecimal.valueOf(it, 2).stripTrailingZeros().toPlainString()
            }.orEmpty())
        }
        var selectedStore by remember(product.id) { mutableStateOf(stores.firstOrNull { !it.deleted && it.id == initial?.storeId }) }
        var priceRevision by remember(product.id) { mutableIntStateOf(0) }
        var priceLoading by remember(product.id) { mutableStateOf(false) }
        var weightText by remember(product.id) { mutableStateOf("1") }
        val weightGrams = if (product.isWeighted)
            com.mok.buylist.data.parseWeightGrams(weightText) else null
        val priceValue = com.mok.buylist.data.parsePriceKopecks(price)
        AppSheet(onDismissRequest = { scannedCustom = null }, containerColor = p.sheet,
            title = { SheetHeader("Отметить покупку") }, minBodyHeight = 430.dp,
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(product.name, color = p.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    if (product.isWeighted) SheetTextField(
                        weightText, { weightText = it }, "Вес, кг",
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
                    SheetTextField(price, { price = it; priceRevision++; priceLoading = false },
                        if (product.isWeighted) "Цена за кг, ₽" else "Цена за единицу, ₽",
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
                    StoreSelectField(stores, selectedStore, onSelected = { store ->
                        selectedStore = store
                        price = ""
                        val revision = ++priceRevision
                        priceLoading = store != null
                        if (store != null) viewModel.latestStorePrice("custom:${product.id}", store.id) { known ->
                            if (selectedStore?.id == store.id && priceRevision == revision) {
                                price = known?.let { java.math.BigDecimal.valueOf(it, 2).stripTrailingZeros().toPlainString() }.orEmpty()
                                priceLoading = false
                            }
                        }
                    }, onCreate = viewModel::createStore)
                }
            },
            confirmButton = {
                SheetActionButton(enabled = !priceLoading && (price.isBlank() || priceValue != null) &&
                    (selectedStore == null || stores.any { !it.deleted && it.id == selectedStore?.id }) &&
                    (!product.isWeighted || weightGrams != null), onClick = {
                    viewModel.buyScannedCustom(product, priceValue, stores.firstOrNull { !it.deleted && it.id == selectedStore?.id }?.name.orEmpty(), weightGrams) { done ->
                        activity?.notifyUser(if (done) "Покупка отмечена" else "Не удалось отметить покупку")
                    }
                    scannedCustom = null
                }) { Text("Куплено") }
            },
        )
    }
    scanLookup?.let { code ->
        var lookupQuery by remember(code) { mutableStateOf(code) }
        var lookupAddressOpen by remember(code) { mutableStateOf(false) }
        var lookupScanning by remember(code) { mutableStateOf(false) }
        if (!lookupScanning) ProductPickerSheet(onDismiss = { scanLookup = null }, title = "Выберите товар", heightFraction = 0.85f) { dismissKeyboard ->
                ProductSearch(lookupQuery, { lookupQuery = it }, trailing = {
                    androidx.compose.material3.IconButton(onClick = { dismissKeyboard(); lookupScanning = true }) {
                        Icon(painterResource(R.drawable.ic_scan_barcode), "Сканировать другой штрихкод",
                            Modifier.size(24.dp), tint = p.text)
                    }
                })
                LentaSuggestions(lookupQuery, Modifier.weight(1f), onSettings = {
                    dismissKeyboard()
                    lookupAddressOpen = true
                }, onAdd = { product ->
                    dismissKeyboard()
                    scanLookup = null
                    val chosen = if (product.ean.isBlank() || product.ean == "null") product.copy(ean = code) else product
                    scope.launch {
                        viewModel.lenta.save(chosen, code)
                        val resolved = viewModel.lenta.savedProduct(chosen.id) ?: chosen
                        pendingWeight = code to resolved
                    }
                })
        }
        if (lookupScanning) BarcodeScannerSheet(onDismiss = { lookupScanning = false }, onCode = { next ->
            lookupQuery = next
            lookupScanning = false
            scanLookup = next
        })
        if (lookupAddressOpen) LentaSettings { lookupAddressOpen = false }
    }
    pendingWeight?.let { (code, product) ->
        val key = "lenta:${product.id}"
        val canonical = sharedIdentities[key] ?: key
        val plannedItem = rows.orEmpty().firstOrNull {
            val itemKey = if (it.item.customProductId.isNotBlank()) "custom:${it.item.customProductId}" else "lenta:${it.item.productId}"
            it.state == RowState.ACTIVE && (sharedIdentities[itemKey] ?: itemKey) == canonical
        }?.item
        val planned = plannedItem?.let { plannedStores[it.id] }?.let { catalogRedirects["store:$it"]?.removePrefix("store:") ?: it }
        val options = priceIndex.prices(key, planned)
        val initialStore = displayShopPrice(key, options, planned)
        val weighted = com.mok.buylist.sync.requiresScannedWeight(product.isWeighted, code)
        var selectedStore by remember(code, product.id) { mutableStateOf(stores.firstOrNull { !it.deleted && it.id == (initialStore?.storeId ?: com.mok.buylist.data.lentaStoreId()) }) }
        var price by remember(code, product.id) { mutableStateOf(initialStore?.priceKopecks?.let {
            java.math.BigDecimal.valueOf(it, 2).stripTrailingZeros().toPlainString()
        }.orEmpty()) }
        var priceRevision by remember(code, product.id) { mutableIntStateOf(0) }
        var priceLoading by remember(code, product.id) { mutableStateOf(false) }
        var weightText by remember(code, product.id) { mutableStateOf(com.mok.buylist.sync.lentaWeightGrams(code)?.let {
            java.math.BigDecimal.valueOf(it.toLong(), 3).stripTrailingZeros().toPlainString()
        }.orEmpty()) }
        val grams = if (weighted) weightText.takeIf { it.isNotBlank() }?.let { com.mok.buylist.data.parseWeightGrams(it) } else null
        val amount = com.mok.buylist.data.parsePriceKopecks(price)
        AppSheet(onDismissRequest = { pendingWeight = null }, containerColor = p.sheet,
            title = { SheetHeader("Отметить покупку") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(product.name, color = p.text, fontWeight = FontWeight.Bold)
                    if (weighted) SheetTextField(weightText, { weightText = it }, "Вес, кг",
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
                    SheetTextField(price, { price = it; priceRevision++; priceLoading = false }, if (weighted) "Цена за кг, ₽" else "Цена за единицу, ₽",
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
                    StoreSelectField(stores, selectedStore, onSelected = { store ->
                        selectedStore = store
                        price = ""
                        val revision = ++priceRevision
                        priceLoading = store != null
                        if (store != null) viewModel.latestStorePrice(key, store.id) { known ->
                            if (selectedStore?.id == store.id && priceRevision == revision) {
                                price = known?.let { java.math.BigDecimal.valueOf(it, 2).stripTrailingZeros().toPlainString() }.orEmpty()
                                priceLoading = false
                            }
                        }
                    }, onCreate = viewModel::createStore, allowUnspecified = false)
                }
            },
            confirmButton = {
                SheetActionButton(onClick = {
                    viewModel.buyScanned(product, amount, grams, stores.firstOrNull { !it.deleted && it.id == selectedStore?.id }?.name.orEmpty()) { done ->
                        activity?.notifyUser(if (done) "Покупка отмечена" else "Не удалось отметить покупку")
                    }
                    pendingWeight = null
                }, enabled = !priceLoading && stores.any { !it.deleted && it.id == selectedStore?.id } &&
                    (!weighted || grams != null) && (price.isBlank() || amount != null)) { Text("Куплено") }
            })
    }
    detailsRow?.let { selected ->
        val families = rememberShoppingFamilies(viewModel)
        val alternatives = families.alternatives(selected.item.nameKey)
        ItemDetailsSheet(selected.item, lentaById[selected.item.productId], lentaAddress,
            refresh?.takeIf { it.first == selected.item.productId }?.second,
            onRefresh = { viewModel.refreshPrice(selected.item.productId) },
            customProducts = customProducts,
            customBarcodes = customBarcodes,
            storeLinks = storeLinks,
            stores = stores,
            archive = archive,
            bought = bought,
            prices = shopPricesByKey[selected.item.id].orEmpty(),
            lentaCodes = lentaBarcodes.filter { it.productId == selected.item.productId && !it.deleted }.map { it.code },
            onReplace = if (!selected.item.deleted && alternatives != null) ({
                replacementItem = selected.item
                detailsRow = null
            }) else null,
            onSaveManualPrice = { amount, done ->
                val key = if (selected.item.productId > 0) "lenta:${selected.item.productId}" else "custom:${selected.item.customProductId}"
                viewModel.saveStoreProduct(com.mok.buylist.data.lentaStoreId(), key, amount, done)
            },
        ) { detailsRow = null }
    }
    replacementItem?.let { original ->
        val families = rememberShoppingFamilies(viewModel)
        val alternatives = families.alternatives(original.nameKey)
        if (alternatives == null) {
            LaunchedEffect(original.id) { replacementItem = null }
        } else {
            var busy by remember(original.id) { mutableStateOf(false) }
            var choice by remember(original.id) { mutableStateOf<String?>(null) }
            var issue by remember(original.id) { mutableStateOf<String?>(null) }
            ProductPickerSheet(onDismiss = { if (!busy) replacementItem = null }, title = "Заменить товар") { hideKeyboard ->
                val row = alternatives.rows.firstOrNull { it.key == choice }
                if (row == null) {
                    Text(original.name, color = p.textSecondary)
                    FamilyVariantList(alternatives, Modifier.weight(1f)) { selected ->
                        if (!busy) { hideKeyboard(); choice = selected.key; issue = null }
                    }
                } else {
                    val weighted = row.custom?.isWeighted == true || row.lenta?.isWeighted == true
                    Text(familyRowName(row), color = p.text)
                    Text(if (weighted == (original.weightGrams != null)) "Количество будет сохранено."
                        else "Единица продажи изменится: будет установлено 1 кг или 1 упаковка.", color = p.textSecondary)
                    Text("Выбранный магазин сохраняется, если он ещё доступен.", color = p.textSecondary)
                    SheetFormError(issue)
                    FreshCutSecondaryButton("Выбрать другой вариант", { choice = null; issue = null }, enabled = !busy)
                    SheetActionButton(enabled = !busy, onClick = {
                        busy = true
                        viewModel.replacePlannedProduct(original, row.key) { error ->
                            busy = false
                            issue = error
                            if (error == null) { replacementItem = null; activity?.notifyUser("Товар заменён") }
                        }
                    }) { Text("Заменить") }
                }
            }
        }
    }
    if (showTheme) {
        ThemeSheet(
            appMode = appMode,
            widgetMode = widgetMode,
            onAppMode = themeSettings::setApp,
            onWidgetMode = { mode ->
                themeSettings.setWidget(mode)
                scope.launch { ShoppingWidget().updateAll(context) }
            },
            onDismiss = { showTheme = false },
        )
    }
}

@Composable
private fun EmptyState(modifier: Modifier = Modifier) {
    FreshCutEmptyState(
        icon = R.drawable.ic_list_check,
        title = stringResource(R.string.empty_title),
        modifier = modifier,
        description = stringResource(R.string.empty_list_description),
    )
}
