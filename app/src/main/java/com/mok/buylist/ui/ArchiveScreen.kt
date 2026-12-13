package com.mok.buylist.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.IconButton
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mok.buylist.lentaCatalog
import com.mok.buylist.data.decodePurchaseEvent
import com.mok.buylist.data.fiscalReceiptPrint
import com.mok.buylist.data.receiptMoney
import com.mok.buylist.R
import com.mok.buylist.data.AppUser
import com.mok.buylist.data.ArchivedList
import com.mok.buylist.data.ShoppingStore
import com.mok.buylist.data.purchaseStoreName
import com.mok.buylist.data.tripMinutes
import com.mok.buylist.ui.theme.UiTextStyles
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.ui.theme.Motion
import java.time.ZoneId

/** Сколько названий показывать в свёрнутой карточке. */
private const val PREVIEW_ITEMS = 3

@Composable
fun ArchiveScreen(
    archive: List<ArchivedList>,
    onBack: () -> Unit,
    onOpenStats: (() -> Unit)?,
    /** Какие товары вернуть в текущий список. */
    onRepeat: (names: List<String>, quantities: List<Int>, events: List<String>) -> Unit,
    onDelete: (ArchivedList) -> Unit,
    /** Известные пользователи: по ним подписывается, кто купил. Пока человек один, подписи не нужны. */
    users: List<AppUser>,
    meId: String,
    initiallyExpandedId: Long? = null,
    viewModel: ShoppingViewModel,
    navigation: @Composable () -> Unit = {},
    listContext: String = "",
    listPicker: @Composable () -> Unit = {},
) {
    val p = LocalPalette.current
    val archiveListState = rememberLazyListState()
    var expandedId by rememberSaveable(initiallyExpandedId) { mutableStateOf(initiallyExpandedId) }
    var pendingDelete by remember { mutableStateOf<ArchivedList?>(null) }
    var receiptUid by rememberSaveable { mutableStateOf<String?>(null) }
    var importingReceipt by rememberSaveable { mutableStateOf(false) }
    var editUid by rememberSaveable { mutableStateOf<String?>(null) }
    var editMissingBarcodes by rememberSaveable { mutableStateOf(false) }
    var receiptImportWarning by remember { mutableStateOf<String?>(null) }
    var details by remember { mutableStateOf<Pair<ArchivedList, Int>?>(null) }
    var selectedProduct by rememberSaveable { mutableStateOf<String?>(null) }
    var skippedForRepeat by rememberSaveable(expandedId) { mutableStateOf(arrayListOf<Int>()) }
    val allArchive by viewModel.archive.collectAsStateWithLifecycle()
    val fiscalReceipts by viewModel.archiveReceipts.collectAsStateWithLifecycle(initialValue = emptyList())
    val orphanReceipts = remember(fiscalReceipts, allArchive, archive) {
        val known = (allArchive + archive).mapTo(HashSet()) { it.uid }
        fiscalReceipts.filter { !it.deleted && it.archiveUid !in known }
    }
    var orphanPrintKey by rememberSaveable { mutableStateOf<String?>(null) }
    val stores by viewModel.stores.collectAsStateWithLifecycle()
    val bought by viewModel.bought.collectAsStateWithLifecycle()
    val products by viewModel.lenta.products.collectAsStateWithLifecycle()
    val customProducts by viewModel.customProducts.collectAsStateWithLifecycle()
    val codes by viewModel.lenta.barcodeRows.collectAsStateWithLifecycle()
    val customCodes by viewModel.customBarcodes.collectAsStateWithLifecycle()
    val links by viewModel.storeProducts.collectAsStateWithLifecycle()
    val redirects by viewModel.catalogRedirects.collectAsStateWithLifecycle()
    val identities by viewModel.catalogIdentities.collectAsStateWithLifecycle()
    val names = remember(products, customProducts, identities, redirects) {
        com.mok.buylist.data.catalogDisplayNames(products, customProducts, identities, redirects)
    }
    val displayArchiveCalculation = catalogComputation(emptyList<com.mok.buylist.data.ArchivedList>(), archive, names) {
        archive.map { com.mok.buylist.data.archiveWithCatalogNames(it, names) }
    }
    val displayArchive by displayArchiveCalculation
    val now = remember { System.currentTimeMillis() }
    val userNames = remember(users) { users.associate { it.id to it.name } }
    val multiUser = users.size > 1
    val orphanPrint = orphanReceipts.firstOrNull { it.key == orphanPrintKey }
        ?.let { runCatching { com.mok.buylist.data.parseReceiptJson(it.json) }.getOrNull() }
    if (orphanPrint != null) {
        ReceiptPrintScreen(fiscalReceiptPrint(orphanPrint), "Сохранённый чек", onBack = { orphanPrintKey = null })
        return
    }
    if (importingReceipt) {
        ReceiptCreateScreen(viewModel, onBack = { importingReceipt = false }, onCreated = { result ->
            importingReceipt = false; editMissingBarcodes = true; editUid = result.uid; receiptImportWarning = result.warning
        })
        return
    }
    val editArchive = allArchive.firstOrNull { it.uid == editUid } ?: archive.firstOrNull { it.uid == editUid }
    if (editArchive != null) {
        ArchiveEditScreen(editArchive, viewModel, onBack = { editUid = null; expandedId = editArchive.id }, initialMissingBarcodes = editMissingBarcodes, catalogNames = names)
        return
    }
    val receiptArchive = allArchive.firstOrNull { it.uid == receiptUid } ?: archive.firstOrNull { it.uid == receiptUid }
    if (receiptArchive != null) {
        ReceiptReviewScreen(receiptArchive, viewModel, onBack = { receiptUid = null })
        return
    }
    if (selectedProduct != null) {
        ProductDetailsScreen(selectedProduct!!, catalogComputation(emptyList<ExpensePurchase>(), allArchive, bought) { expensePurchases(allArchive, bought) }.value,
            users, viewModel, onBack = { selectedProduct = null }, navigation = navigation)
        return
    }
    details?.let { (list, index) ->
        ArchiveProductDetails(com.mok.buylist.data.archiveWithCatalogNames(list, names), index, userNames, meId, multiUser, stores,
            onProduct = { id -> selectedProduct = identities[id] ?: id },
            onDismiss = { details = null }, navigation = navigation)
        return
    }
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().background(p.background)) {
        val count = tripCountLabel(archive.distinctBy { it.uid }.size)
        if (initiallyExpandedId != null) {
            SubScreenHeader(stringResource(R.string.archive_title), onBack)
        } else {
            FreshCutRootHeader("ИСТОРИЯ", stringResource(R.string.archive_title),
                listOf(listContext, count).filter { it.isNotBlank() }.joinToString(" · ")) {
                listPicker()
                HeaderButton(R.drawable.ic_receipt, "Импортировать чек", { importingReceipt = true })
                if (archive.isNotEmpty() && onOpenStats != null) {
                    HeaderButton(R.drawable.ic_chart, stringResource(R.string.stats_open), onOpenStats)
                }
            }
        }
        receiptImportWarning?.let {
            Text("Архив создан, но чек не прикреплён: $it", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = p.error, style = UiTextStyles.caption)
        }
        if (!displayArchiveCalculation.isReady) {
            FreshCutLoading("Загружаем архив…", Modifier.weight(1f))
        } else if (displayArchive.isEmpty() && orphanReceipts.isEmpty()) {
            EmptyArchive(Modifier.weight(1f))
        } else {
            LazyColumn(
                Modifier.weight(1f),
                state = archiveListState,
                contentPadding = PaddingValues(
                    start = 20.dp,
                    end = 20.dp,
                    top = 0.dp,
                    bottom = 8.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (orphanReceipts.isNotEmpty()) {
                    item(key = "orphan-receipts-header") {
                        Text("Чеки без похода", color = p.text, style = UiTextStyles.panelTitle)
                        Text("Исходные чеки сохранены. Удалённые покупки не учитываются в расходах.",
                            color = p.textSecondary, style = UiTextStyles.caption)
                    }
                    items(orphanReceipts, key = { "orphan:" + it.key }) { row ->
                        val document = remember(row.json) { runCatching { com.mok.buylist.data.parseReceiptJson(row.json) }.getOrNull() }
                        if (document != null) FreshCutListRow(R.drawable.ic_receipt, "Чек № " + document.fd,
                            formatUiReceiptDate(document.date), value = receiptMoney(document.total),
                            onClick = { orphanPrintKey = row.key })
                        else Text("Сохранённый чек требует проверки", color = p.textSecondary)
                    }
                }
                itemsIndexed(displayArchive, key = { _, list -> list.id }) { index, list ->
                    ArchiveCard(
                        list = list,
                        now = now,
                        expanded = expandedId == list.id,
                        featured = index == 0,
                        onToggle = { expandedId = if (expandedId == list.id) null else list.id },
                        skipped = if (expandedId == list.id) skippedForRepeat.toSet() else emptySet(),
                        onSelectionChange = { skippedForRepeat = ArrayList(it) },
                        onRepeat = {
                            val indices = list.names.indices.filter { it !in skippedForRepeat }
                            if (indices.isNotEmpty()) {
                                onRepeat(indices.map { list.names[it] },
                                    indices.map { list.counts[it] }, indices.map { list.events[it] })
                            }
                        },
                        onDelete = { pendingDelete = list },
                        onReceipt = { receiptUid = list.uid },
                        onEdit = { editMissingBarcodes = false; editUid = list.uid },
                        onInfo = { index -> details = list to index },
                        buyers = remember(list) { listBuyers(list) },
                        userNames = userNames,
                        meId = meId,
                        showBuyers = multiUser,
                        stores = stores,
                        modifier = Modifier.animateItem(
                            fadeInSpec = Motion.smooth(),
                            placementSpec = null,
                            fadeOutSpec = Motion.smooth(Motion.Quick),
                        ),
                    )
                }
            }
        }
        navigation()
    }

    pendingDelete?.let { list ->
        AppSheet(
            onDismissRequest = { pendingDelete = null },
            containerColor = p.sheet,
            title = { Text(stringResource(R.string.archive_delete_title), color = p.text, fontWeight = FontWeight.ExtraBold) },
            text = { Text(stringResource(R.string.archive_delete_text), color = p.textSecondary) },
            confirmButton = {
                SheetActionButton(onClick = { onDelete(list); pendingDelete = null }, destructive = true) {
                    Text(stringResource(R.string.archive_delete))
                }
            },
            dismissButton = {
                SheetActionButton(onClick = { pendingDelete = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

/** «32 мин», «1 ч 05 мин», «2 ч». */
@Composable
internal fun durationText(minutes: Int): String = when {
    minutes < 60 -> stringResource(R.string.duration_minutes, minutes)
    minutes % 60 == 0 -> stringResource(R.string.duration_hours, minutes / 60)
    else -> stringResource(R.string.duration_hours_minutes, minutes / 60, minutes % 60)
}

/** Шапка вложенного экрана: «назад», заголовок и кнопки справа. */
@Composable
internal fun SubScreenHeader(title: String, onBack: () -> Unit, titleFontSize: androidx.compose.ui.unit.TextUnit = 24.sp, trailing: @Composable () -> Unit = {}) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        HeaderButton(R.drawable.ic_back, "Назад", onBack)
        Spacer(Modifier.width(12.dp))
        Text(title, Modifier.weight(1f), color = p.text,
            style = UiTextStyles.subScreenTitle.copy(fontSize = titleFontSize))
        trailing()
    }
}

@Composable
internal fun HeaderButton(icon: Int, description: String, onClick: () -> Unit) {
    FreshCutToolbarAction(icon, description, onClick, tint = LocalPalette.current.onHeader)
}

@Composable
private fun ArchiveCard(
    list: ArchivedList,
    now: Long,
    expanded: Boolean,
    featured: Boolean,
    skipped: Set<Int>,
    onSelectionChange: (Set<Int>) -> Unit,
    onToggle: () -> Unit,
    onRepeat: () -> Unit,
    onDelete: () -> Unit,
    onReceipt: () -> Unit,
    onEdit: () -> Unit,
    onInfo: (Int) -> Unit,
    /** Кто купил: один человек подписывается на самом списке, несколько — на товарах. */
    buyers: ListBuyers,
    userNames: Map<String, String>,
    meId: String,
    showBuyers: Boolean,
    stores: List<ShoppingStore>,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    val names = list.names
    val chosen = names.indices.count { it !in skipped }
    val storeNames = list.events.mapNotNull { purchaseStoreName(decodePurchaseEvent(it), stores) }.distinct()
    val youLabel = stringResource(R.string.archive_buyer_you)
    fun buyerLabel(id: String): String = when {
        id.isEmpty() -> ""
        id == meId -> youLabel
        else -> userNames[id].orEmpty()
    }
    // Подпись на карточке: имя, если всё купил один; «Аня + Борис», если покупали вместе.
    val listLabel = if (!showBuyers) null else when (buyers) {
        is ListBuyers.One -> buyerLabel(buyers.id).ifEmpty { null }
        is ListBuyers.Mixed -> buyers.ids.map { buyerLabel(it) }.filter { it.isNotEmpty() }.distinct().joinToString(" + ").ifEmpty { null }
        ListBuyers.Unknown -> null
    }
    val today = stringResource(R.string.archive_today)
    val yesterday = stringResource(R.string.archive_yesterday)
    // Интерфейс приложения сейчас локализован на русский; системный язык не должен менять месяц в архиве.
    val locale = java.util.Locale.forLanguageTag("ru-RU")
    val date = remember(list.completedAt, now, today, yesterday, locale) {
        formatArchiveDate(list.completedAt, now, ZoneId.systemDefault(), today, yesterday, locale)
    }
    val arrow = animateFloatAsState(if (expanded) 180f else 0f, Motion.smooth(), label = "archive-arrow")
    val spent = com.mok.buylist.data.archivedPurchaseTotal(list)
    val amount = if (spent.known > 0) formatAmount(spent) else "—"
    Column(modifier.fillMaxWidth().animateContentSize(Motion.smooth())) {
        if (!featured && !expanded) {
            Column(Modifier.fillMaxWidth()) {
                FreshCutListRow(R.drawable.ic_archive, date,
                    (storeNames + listOfNotNull(listLabel)).joinToString(" · ").ifBlank { "Завершённый поход" },
                    value = amount, onClick = onToggle)
            }
        } else Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(UiMetrics.featureCardRadius))
                .background(p.card)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onToggle), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(date, color = p.text, style = UiTextStyles.panelTitle)
                    val subtitle = (storeNames + listOfNotNull(listLabel)).joinToString(" · ")
                    if (subtitle.isNotBlank()) Text(subtitle, color = p.textSecondary, style = UiTextStyles.bodySmall)
                }
                Icon(painterResource(R.drawable.ic_chevron_down), contentDescription = if (expanded) "Свернуть" else "Развернуть",
                    Modifier.size(24.dp).graphicsLayer { rotationZ = arrow.value }, tint = p.textSecondary)
            }
            Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onToggle)) {
                Text(amount, color = p.text, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.SemiBold)
            }
            if (expanded) {
                Column(Modifier.padding(top = 8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Выбрано $chosen из ${names.size}", Modifier.weight(1f),
                            color = p.textSecondary, style = UiTextStyles.captionMedium)
                        TextButton(onClick = {
                            onSelectionChange(if (chosen == names.size) names.indices.toSet() else emptySet())
                        }, enabled = names.isNotEmpty()) {
                            Text(if (chosen == names.size) "Снять все" else "Выбрать все", color = p.text, style = UiTextStyles.bodySmall)
                        }
                    }
                    names.forEachIndexed { index, name ->
                        ArchiveItemRow(name, null, false, index !in skipped,
                            onToggle = { onSelectionChange(if (index in skipped) skipped - index else skipped + index) },
                            onInfo = { onInfo(index) })
                    }
                    Spacer(Modifier.height(12.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(p.chipBorder.copy(alpha = 0.6f)))
                    Row(
                        Modifier.fillMaxWidth().padding(top = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        FreshCutToolbarAction(R.drawable.ic_repeat, "Купить снова", onRepeat, primary = true, enabled = chosen > 0)
                        FreshCutToolbarAction(R.drawable.ic_receipt, "Чеки похода", onReceipt)
                        FreshCutToolbarAction(R.drawable.ic_edit, "Состав и штрихкоды", onEdit)
                        Spacer(Modifier.weight(1f))
                        val deleteLabel = stringResource(R.string.archive_delete)
                        Box(
                            Modifier
                                .size(UiMetrics.touchTarget)
                                .clip(RoundedCornerShape(UiMetrics.iconRadius))
                                .background(p.error.copy(alpha = if (p.isDark) 0.16f else 0.1f))
                                .clickable(role = Role.Button, onClickLabel = deleteLabel, onClick = onDelete),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(painterResource(R.drawable.ic_trash), contentDescription = deleteLabel, Modifier.size(22.dp), tint = p.text)
                        }
                    }
                }
            }
        }
    }
}
@Composable
private fun ArchiveItemRow(name: String, store: String?, impulsive: Boolean, checked: Boolean, onToggle: () -> Unit, onInfo: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(UiMetrics.nestedRadius))
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = { onToggle() },
            colors = CheckboxDefaults.colors(checkedColor = p.actionFill, checkmarkColor = p.actionInk,
                uncheckedColor = p.textSecondary),
        )
        Spacer(Modifier.width(4.dp))
        Column(Modifier.weight(1f)) {
            Text(name, color = if (checked) p.text else p.textSecondary,
                style = UiTextStyles.bodyMedium)
            if (store != null) Text(store, color = p.textSecondary, style = UiTextStyles.caption)
            if (impulsive) Text("Импульсивная покупка", color = p.accent, style = UiTextStyles.caption)
        }
        IconButton(onClick = onInfo) {
            Icon(painterResource(R.drawable.ic_info), contentDescription = "Информация о товаре: $name", tint = p.iconMuted, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
private fun ArchiveProductDetails(list: ArchivedList, index: Int, userNames: Map<String, String>, meId: String, showBuyers: Boolean,
    stores: List<ShoppingStore>, onProduct: (String) -> Unit, onDismiss: () -> Unit, navigation: @Composable () -> Unit) {
    val p = LocalPalette.current
    val event = remember(list, index) { decodePurchaseEvent(list.events[index]) }
    val products by LocalContext.current.lentaCatalog.products.collectAsStateWithLifecycle()
    val image = products.firstOrNull { it.id == event?.productId }?.image.orEmpty()
    val price = event?.unitPrice
    val total = price?.let { if (event.weightGrams != null) com.mok.buylist.data.priceForWeight(it, event.weightGrams)
        else runCatching { Math.multiplyExact(it, event.quantity.toLong()) }.getOrNull() }
    fun money(value: Long): String = formatUiMoney(value)
    val name = list.names.getOrNull(index) ?: event?.name.orEmpty()
    val buyerId = event?.buyer?.ifBlank { null } ?: list.buyerIds.getOrNull(index).orEmpty()
    val buyer = if (buyerId == meId) stringResource(R.string.archive_buyer_you)
        else userNames[buyerId].orEmpty()
    val store = purchaseStoreName(event, stores)
    val quantity = event?.quantity ?: list.counts.getOrNull(index) ?: 1
    val weight = event?.weightGrams
    val quantityText = weight?.let {
        formatUiWeight(it.toLong())
    } ?: "$quantity шт."
    val productKey = event?.customProductId?.takeIf { it.isNotBlank() }?.let { "custom:$it" }
        ?: event?.productId?.let { "lenta:$it" }

    BackHandler(onBack = onDismiss)
    Column(Modifier.fillMaxSize().background(p.background)) {
        SubScreenHeader("Покупка", onDismiss)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val customId = event?.customProductId.orEmpty()
                if (customId.isNotBlank()) CustomProductImage(customId, Modifier.size(84.dp))
                else LentaImage(image, Modifier.size(84.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(name, color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp)
                    Text(java.time.format.DateTimeFormatter.ofPattern("d MMMM, HH:mm", java.util.Locale.forLanguageTag("ru-RU"))
                        .format(java.time.Instant.ofEpochMilli(list.completedAt).atZone(ZoneId.systemDefault())),
                        color = p.textSecondary, style = UiTextStyles.bodySmall)
                }
            }
            AppCard(radius = UiMetrics.featureCardRadius) {
                Text("СТОИМОСТЬ ПОКУПКИ", color = p.textSecondary, style = UiTextStyles.micro.copy(fontWeight = FontWeight.SemiBold))
                Text(total?.let(::money) ?: "Цена не указана", color = p.text, style = UiTextStyles.totalValue)
            }
            Spacer(Modifier.height(12.dp))
            Column {
                FreshCutDetailLine("Количество", quantityText)
                FreshCutDetailLine(if (weight != null) "Цена за кг" else "Цена за единицу", price?.let(::money) ?: "—")
                FreshCutDetailLine("Магазин", store ?: "Не указан")
                FreshCutDetailLine("Покупатель", buyer.ifBlank { "Не указан" })
            }
        }
        productKey?.let { key ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
                SheetActionButton(onClick = { onProduct(key) }) { Text("Открыть товар") }
            }
        }
        navigation()
    }
}

@Composable
private fun EmptyArchive(modifier: Modifier = Modifier) {
    FreshCutEmptyState(
        icon = R.drawable.ic_archive,
        title = stringResource(R.string.archive_empty_title),
        modifier = modifier,
        description = stringResource(R.string.empty_archive_description),
    )
}
