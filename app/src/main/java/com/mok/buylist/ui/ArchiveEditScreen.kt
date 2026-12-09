package com.mok.buylist.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import com.mok.buylist.R
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mok.buylist.data.*
import com.mok.buylist.ui.theme.LocalPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.math.BigDecimal

@Composable
internal fun ArchiveEditScreen(initial: ArchivedList, viewModel: ShoppingViewModel, onBack: () -> Unit, initialMissingBarcodes: Boolean = false, catalogNames: Map<String, String> = emptyMap()) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    val archives by viewModel.archive.collectAsStateWithLifecycle()
    val stores by viewModel.stores.collectAsStateWithLifecycle()
    val archive = archives.firstOrNull { it.uid == initial.uid } ?: initial
    val events = archive.events.mapNotNull(::decodePurchaseEvent)
    val users by viewModel.users.collectAsStateWithLifecycle()
    val profile by viewModel.profile.collectAsStateWithLifecycle()
    val buyerNames = remember(users, profile) {
        users.associate { it.id to it.name } + listOfNotNull(profile?.let { it.id to it.name }).toMap()
    }
    val buyerIds = remember(archive) { archivePurchaseBuyerIds(archive) }
    var buyerEditor by rememberSaveable(initial.uid) { mutableStateOf(false) }
    val own by viewModel.customBarcodes.collectAsStateWithLifecycle()
    val lenta by viewModel.lenta.barcodeRows.collectAsStateWithLifecycle()
    fun displayName(event: PurchaseEvent): String {
        val key = event.customProductId.takeIf { it.isNotBlank() }?.let(::customKey)
            ?: event.productId?.let { "lenta:$it" }
        return key?.let(catalogNames::get) ?: event.name
    }
    fun hasProduct(event: PurchaseEvent) = event.customProductId.isNotBlank() || event.productId != null
    fun codes(event: PurchaseEvent): List<String> = if (event.customProductId.isNotBlank())
        own.filter { !it.deleted && it.productId == event.customProductId }.map { it.code }
    else if (event.productId != null) lenta.filter { !it.deleted && it.productId == event.productId }.map { it.code }
    else emptyList()
    val products = events.filter(::hasProduct).distinctBy { if (it.customProductId.isNotBlank()) "custom:" + it.customProductId else "lenta:" + it.productId }
    val missingProducts = products.filter { codes(it).isEmpty() }
    val hasMissingBarcodes = missingProducts.isNotEmpty()
    var onlyMissing by rememberSaveable(initial.uid) { mutableStateOf(initialMissingBarcodes) }
    LaunchedEffect(hasMissingBarcodes) {
        if (!hasMissingBarcodes) onlyMissing = false
    }
    var scanEvent by remember { mutableStateOf<PurchaseEvent?>(null) }
    var pendingBarcode by remember { mutableStateOf<Pair<PurchaseEvent, String>?>(null) }
    var editing by remember { mutableStateOf<PurchaseEvent?>(null) }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<PurchaseEvent?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    BackHandler { if (!busy) onBack() }
    Column(Modifier.fillMaxSize().background(p.background).navigationBarsPadding()) {
        SubScreenHeader("Состав архива", { if (!busy) onBack() })
        if (hasMissingBarcodes) {
            FreshCutTabs(listOf("Все покупки", "Без штрихкода"), if (onlyMissing) 1 else 0,
                { if (!busy) onlyMissing = it == 1 }, Modifier.padding(horizontal = 20.dp))
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { FreshCutDetailLine("Итого", receiptMoney(archivedPurchaseTotal(archive).kopecks)) }
            item(key = "archive-buyers") {
                FreshCutListRow(R.drawable.ic_user_round, "Покупатели",
                    buyerIds.distinct().joinToString(" + ") { archiveBuyerName(it, buyerNames, profile?.id.orEmpty()) },
                    onClick = if (!busy && buyerIds.isNotEmpty()) ({ buyerEditor = true }) else null)
            }
            items(if (onlyMissing && hasMissingBarcodes) missingProducts else events, key = { it.id }) { event ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(displayName(event), color = p.text, fontWeight = FontWeight.SemiBold)
                    val amount = event.weightGrams?.let { formatUiWeight(it.toLong()) } ?: "${event.quantity} шт."
                    Text("$amount · ${event.unitPrice?.let(::receiptMoney) ?: "Без цены"} · ${purchaseStoreName(event, stores).orEmpty()}",
                        color = p.textSecondary, fontSize = 13.sp)
                    if (hasProduct(event)) Text(codes(event).joinToString("\n").ifBlank { "Штрихкод не указан" },
                        color = p.textSecondary, fontSize = 13.sp)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(UiMetrics.gap),
                        verticalAlignment = Alignment.CenterVertically) {
                        FreshCutToolbarAction(R.drawable.ic_edit, "Изменить покупку", { editing = event }, enabled = !busy)
                        FreshCutToolbarAction(R.drawable.ic_scan_barcode, "Добавить штрихкод", { scanEvent = event },
                            enabled = !busy && hasProduct(event))
                        Spacer(Modifier.weight(1f))
                        FreshCutToolbarAction(R.drawable.ic_trash, "Удалить покупку", { deleting = event },
                            enabled = !busy && archive.names.size > 1)
                    }
                }
            }
            message?.let { notice -> item { Text(notice, color = p.text, fontSize = 13.sp) } }
            if (events.size != archive.names.size) item { Text("Старые записи без сведений о покупке не редактируются здесь.", color = p.textSecondary, fontSize = 12.sp) }
            error?.let { issue -> item { Text(issue, color = p.error, fontSize = 13.sp) } }
        }
        Column(Modifier.padding(20.dp)) {
            SheetActionButton(enabled = !busy, onClick = { adding = true }) { Text("Добавить покупку") }
        }
    }
    if (buyerEditor) ArchiveBuyerEditor(archive, archives, buyerNames, profile?.id.orEmpty(), viewModel,
        onDismiss = { buyerEditor = false }, onSaved = { buyerEditor = false; error = null; message = "Покупатели обновлены" })
    scanEvent?.let { event ->
        BarcodeScannerSheet(onDismiss = { scanEvent = null }, onCode = { code ->
            scanEvent = null; pendingBarcode = event to code
        })
    }
    pendingBarcode?.let { (event, code) ->
        AppSheet(onDismissRequest = { pendingBarcode = null }, containerColor = p.sheet,
            title = { SheetHeader("Добавить штрихкод?") },
            text = { Text(displayName(event) + "\n" + code + "\nПредыдущие штрихкоды сохранятся.", color = p.text) },
            confirmButton = { SheetActionButton(enabled = !busy, onClick = {
                pendingBarcode = null
                scope.launch {
                    busy = true; error = null; message = null
                    try {
                        error = viewModel.addArchiveBarcode(event.id, code, archive)
                        if (error == null) message = "Штрихкод добавлен"
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = "Не удалось сохранить штрихкод" }
                    finally { busy = false }
                }
            }) { Text("Добавить") } })
    }
    if (adding || editing != null) {
        val event = editing
        ArchivePurchaseEditor(event, viewModel, stores, displayTitle = event?.let(::displayName), defaultStore = events.mapNotNull { purchaseStoreName(it, stores) }.distinct().singleOrNull().orEmpty(),
            onDismiss = { editing = null; adding = false },
            onSave = { name, code, store, price, quantity, grams, product, customId ->
                val result = viewModel.editArchivePurchase(archive, event?.id, name, code, store, price, quantity, grams, product, customId)
                if (result == null) { editing = null; adding = false }
                result
            })
    }
    deleting?.let { event -> AppSheet(onDismissRequest = { deleting = null }, containerColor = p.sheet,
        title = { SheetHeader("Удалить покупку?") }, text = { Text(displayName(event) + "\nТовар останется в каталоге.", color = p.text) },
        confirmButton = { SheetActionButton(destructive = true, onClick = {
            deleting = null
            scope.launch {
                busy = true
                try { error = viewModel.removeReceiptExtra(archive, setOf(event.id)) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { error = "Не удалось удалить покупку" }
                finally { busy = false }
            }
        }) { Text("Удалить") } }) }
}

/** Имена разных профилей не считаются тождественными без выбора пользователя. */
private fun archiveBuyerName(id: String, names: Map<String, String>, meId: String): String {
    if (id.isBlank()) return "Не указан"
    val name = names[id]?.takeIf { it.isNotBlank() } ?: "Неизвестный профиль"
    if (id == meId) return "$name (Вы)"
    val duplicate = names.any { (otherId, otherName) -> otherId != id && otherId != meId && otherName == name }
    return if (duplicate || id !in names) "$name · ${id.takeLast(6)}" else name
}

@Composable
private fun ArchiveBuyerField(label: String, selectedId: String?, options: List<String>,
    names: Map<String, String>, meId: String, enabled: Boolean, onSelect: (String) -> Unit) {
    val p = LocalPalette.current
    var expanded by remember { mutableStateOf(false) }
    Box {
        AppFieldFrame(label, rowModifier = Modifier.clickable(enabled = enabled && options.isNotEmpty()) { expanded = true }) {
            Text(selectedId?.let { archiveBuyerName(it, names, meId) } ?: "Выберите покупателя",
                Modifier.weight(1f), color = p.text)
            Icon(painterResource(R.drawable.ic_chevron_down), "Выбрать покупателя", Modifier.size(20.dp), tint = p.textSecondary)
        }
        AppDropdownMenu(expanded, { expanded = false }) {
            options.forEach { id ->
                AppDropdownMenuItem(text = { Text(archiveBuyerName(id, names, meId)) },
                    onClick = { expanded = false; onSelect(id) })
            }
        }
    }
}

@Composable
private fun ArchiveBuyerEditor(archive: ArchivedList, archives: List<ArchivedList>, names: Map<String, String>,
    meId: String, viewModel: ShoppingViewModel, onDismiss: () -> Unit, onSaved: () -> Unit) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    var allArchives by rememberSaveable { mutableStateOf(false) }
    val available = remember(archive, archives, allArchives) {
        if (allArchives) (archives + archive).distinctBy { it.uid } else listOf(archive)
    }
    val sourceOptions = remember(available) { available.flatMap(::archivePurchaseBuyerIds).distinct() }
    var sourceId by rememberSaveable { mutableStateOf<String?>(null) }
    var targetId by rememberSaveable { mutableStateOf(meId.takeIf { it.isNotBlank() }) }
    var busy by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<String?>(null) }
    val destinations = names.keys.filter { it.isNotBlank() && it != sourceId }.sortedBy { archiveBuyerName(it, names, meId) }
    val selectedArchives = available.filter { sourceId in archivePurchaseBuyerIds(it) }
    val count = selectedArchives.sumOf { list -> archivePurchaseBuyerIds(list).count { it == sourceId } }
    val valid = sourceId != null && sourceId in sourceOptions && targetId in destinations && count > 0
    AppSheet(onDismissRequest = { if (!busy) onDismiss() }, required = busy, containerColor = p.sheet,
        title = { SheetHeader("Редактировать покупателей") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FreshCutSegments(listOf("Этот архив", "Все архивы"), if (allArchives) 1 else 0,
                    { index -> if (!busy) { allArchives = index == 1; issue = null } })
                ArchiveBuyerField("Заменить покупателя", sourceId, sourceOptions, names, meId, !busy) {
                    sourceId = it
                    if (targetId == it) targetId = null
                    issue = null
                }
                ArchiveBuyerField("На покупателя", targetId, destinations, names, meId, !busy) {
                    targetId = it; issue = null
                }
                if (count > 0) Text("Покупок: $count · Архивов: ${selectedArchives.size}", color = p.textSecondary, fontSize = 13.sp)
                Text("Изменятся только покупатели в выбранных архивах текущего списка. Товары, цены, чеки и профили останутся без изменений.",
                    color = p.textSecondary, fontSize = 13.sp)
                SheetFormError(issue)
            }
        },
        confirmButton = {
            SheetSaveAction(valid = valid, busy = busy, label = "Сохранить", onSave = {
                val source = sourceId ?: return@SheetSaveAction
                val target = targetId ?: return@SheetSaveAction
                busy = true; issue = null
                scope.launch {
                    try {
                        issue = viewModel.replaceArchiveBuyer(selectedArchives, source, target)
                        if (issue == null) onSaved()
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { issue = "Не удалось изменить покупателей" }
                    finally { busy = false }
                }
            })
        })
}

@Composable
private fun ArchivePurchaseEditor(event: PurchaseEvent?, viewModel: ShoppingViewModel, stores: List<ShoppingStore>, displayTitle: String?, defaultStore: String, onDismiss: () -> Unit,
    onSave: suspend (String, String, String, Long?, Int, Int?, LentaProduct?, String?) -> String?) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    var picker by remember { mutableStateOf(event == null) }
    var pickedLenta by remember { mutableStateOf<LentaProduct?>(null) }
    var pickedCustom by remember { mutableStateOf<CustomProduct?>(null) }
    var createNew by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf(event?.name.orEmpty()) }
    var code by remember { mutableStateOf("") }
    val activeStores = stores.filterNot { it.deleted }
    val historicalStoreName = purchaseStoreName(event, stores)
    val initialStore = if (event != null && event.storeId.isNotBlank())
        activeStores.firstOrNull { it.id == event.storeId }
    else activeStores.firstOrNull { it.name == (historicalStoreName ?: defaultStore) }
    var selectedStore by remember(event?.id) { mutableStateOf(initialStore) }
    var price by remember(event?.id) { mutableStateOf(event?.unitPrice?.let { BigDecimal.valueOf(it, 2).toPlainString() }.orEmpty()) }
    var priceRevision by remember(event?.id) { mutableIntStateOf(0) }
    var priceLoading by remember(event?.id) { mutableStateOf(false) }
    var weighted by remember { mutableStateOf(event?.weightGrams != null) }
    var quantity by remember { mutableStateOf(event?.quantity?.toString() ?: "1") }
    var weight by remember { mutableStateOf(event?.weightGrams?.let { BigDecimal.valueOf(it.toLong(), 3).toPlainString() } ?: "1") }
    var busy by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<String?>(null) }
    var scanner by remember { mutableStateOf(false) }
    fun refreshPrice(store: ShoppingStore?) {
        val revision = ++priceRevision
        price = ""
        val key = when {
            event != null && event.customProductId.isNotBlank() -> customKey(event.customProductId)
            event?.productId != null -> "lenta:${event.productId}"
            pickedCustom != null -> customKey(checkNotNull(pickedCustom).id)
            pickedLenta != null -> "lenta:${checkNotNull(pickedLenta).id}"
            else -> ""
        }
        priceLoading = store != null && key.isNotBlank()
        if (store != null && key.isNotBlank()) viewModel.latestStorePrice(key, store.id, event?.id) { known ->
            if (selectedStore?.id == store.id && priceRevision == revision) {
                price = known?.let { BigDecimal.valueOf(it, 2).stripTrailingZeros().toPlainString() }.orEmpty()
                priceLoading = false
            }
        }
    }
    val parsed = if (price.isBlank()) null else parsePriceKopecks(price)
    val grams = if (weighted && weight.isNotBlank()) parseWeightGrams(weight) else null
    val count = if (weighted) 1 else quantity.toIntOrNull()?.takeIf { it in 1..999 }
    val valid = (event != null || createNew || pickedLenta != null || pickedCustom != null) && name.isNotBlank() && activeStores.any { it.id == selectedStore?.id } && !priceLoading && (price.isBlank() || parsed != null) &&
        count != null && (!weighted || grams != null) && (code.isBlank() || validProductBarcode(code))
    val draft = listOf(name, code, selectedStore?.id.orEmpty(), price, weighted.toString(), quantity, weight)
    val initialDraft = remember(event?.id) { draft }
    if (picker) {
        ArchiveProductPicker(viewModel, code.ifBlank { name }, initialName = name,
            onLenta = { product ->
                pickedLenta = product; pickedCustom = null; createNew = false
                name = product.name; code = ""; weighted = product.isWeighted == true; picker = false
                refreshPrice(selectedStore)
            },
            onCustom = { product ->
                pickedLenta = null; pickedCustom = product; createNew = false
                name = product.name; code = ""; weighted = product.isWeighted; picker = false
                refreshPrice(selectedStore)
            },
            onNew = { newName, newCode ->
                pickedLenta = null; pickedCustom = null; createNew = true
                name = newName; code = newCode; picker = false
                refreshPrice(selectedStore)
            },
            onDismiss = { if (name.isBlank()) onDismiss() else picker = false })
        return
    }
    AppSheet(onDismissRequest = { if (!busy) onDismiss() }, required = busy, containerColor = p.sheet,
        hasUnsavedChanges = draft != initialDraft || (event == null && (createNew || pickedLenta != null || pickedCustom != null)),
        title = { SheetHeader(if (event == null) "Добавить покупку" else "Редактировать покупку") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (event == null) {
                if (createNew) {
                    SheetTextField(name, { name = it.take(200) }, "Название")
                    SheetTextField(code, { code = it.take(14) }, "Штрихкод (необязательно)",
                        trailingAction = { FreshCutToolbarAction(R.drawable.ic_camera, "Сканировать штрихкод", { scanner = true }, quiet = true) })
                } else Text(name, color = p.text, fontWeight = FontWeight.SemiBold)
                FreshCutSecondaryButton("Выбрать другой товар", { picker = true }, enabled = !busy)
            } else Text(displayTitle ?: event.name, color = p.text, fontWeight = FontWeight.SemiBold)
            if (event != null && selectedStore == null && historicalStoreName != null)
                Text("Прежний магазин: $historicalStoreName", color = p.textSecondary, fontSize = 13.sp)
            StoreSelectField(stores, selectedStore, onSelected = { store ->
                if (store?.id != selectedStore?.id) {
                    selectedStore = store
                    refreshPrice(store)
                }
            }, onCreate = viewModel::createStore, allowUnspecified = false)
            ProductUnitSelector(if (weighted) 1 else 0, { weighted = it == 1 })
            if (weighted) SheetTextField(weight, { weight = it.take(12) }, "Вес, кг")
            else SheetTextField(quantity, { quantity = it.take(3) }, "Количество, шт.")
            SheetTextField(price, { price = it.take(16); priceRevision++; priceLoading = false }, if (weighted) "Цена за кг" else "Цена за штуку")
            SheetFormError(issue)
        } },
        confirmButton = { SheetSaveAction(valid = valid, busy = busy, onSave = {
            if (!busy) {
                busy = true
                issue = null
                scope.launch {
                    try { issue = onSave(name, code, checkNotNull(activeStores.firstOrNull { it.id == selectedStore?.id }).name, parsed, checkNotNull(count), grams, pickedLenta, pickedCustom?.id) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { issue = e.message?.take(200) ?: "Не удалось сохранить покупку" }
                    finally { busy = false }
                }
            }
        }) })
    if (scanner) BarcodeScannerSheet(onDismiss = { scanner = false }, onCode = { code = it; scanner = false })
}
