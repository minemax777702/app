package com.mok.buylist.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mok.buylist.data.*
import com.mok.buylist.ui.theme.UiTextStyles
import com.mok.buylist.ui.theme.LocalPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ReceiptCreateScreen(viewModel: ShoppingViewModel, onBack: () -> Unit, onCreated: (ReceiptArchiveResult) -> Unit) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    var document by remember { mutableStateOf<ReceiptDocument?>(null) }
    var scanner by remember { mutableStateOf(false) }
    var tokenAvailable by remember { mutableStateOf<Boolean?>(null) }
    var qr by remember { mutableStateOf("") }
    var store by remember { mutableStateOf("") }
    var storeChosenManually by remember { mutableStateOf(false) }
    var mappedStoreId by remember { mutableStateOf<String?>(null) }
    var aliasBusy by remember { mutableStateOf(false) }
    var aliasIssue by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var catalogPlan by remember { mutableStateOf<ReceiptCatalogPlan?>(null) }
    var catalogRetry by remember { mutableIntStateOf(0) }
    val selections = remember { mutableStateMapOf<Int, String>() }
    val units = remember { mutableStateMapOf<Int, Int>() }
    val stores by viewModel.stores.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        try { tokenAvailable = viewModel.hasReceiptApiToken() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { tokenAvailable = false; issue = "Не удалось прочитать настройки API" }
    }
    fun accept(receipt: ReceiptDocument) {
        document = receipt
        catalogPlan = null; selections.clear()
        storeChosenManually = false
        mappedStoreId = null
        aliasIssue = null
        store = resolveReceiptStore(receipt.seller, stores)?.name.orEmpty()
        units.clear()
    }
    fun fetch(code: String) {
        qr = code
        val parsed = parseFiscalQr(code) ?: run { issue = "Некорректный QR-код чека"; return }
        if (tokenAvailable != true || busy) return
        scope.launch {
            busy = true; issue = null
            try { accept(viewModel.fetchReceipt(parsed)) }
            catch (e: CancellationException) { throw e }
            catch (e: ReceiptApiException) { issue = e.message }
            catch (_: Exception) { issue = "Не удалось получить чек. Попробуйте ещё раз" }
            finally { busy = false }
        }
    }
    val receipt = document
    LaunchedEffect(receipt?.key) {
        val current = receipt ?: return@LaunchedEffect
        val id = viewModel.receiptStoreAlias(current.seller)
        if (document?.key == current.key) mappedStoreId = id
    }
    LaunchedEffect(receipt?.key, mappedStoreId, stores, storeChosenManually) {
        val current = receipt ?: return@LaunchedEffect
        if (!storeChosenManually) store = resolveReceiptStoreAlias(current.seller, stores, mappedStoreId)?.name.orEmpty()
    }
    val lines = remember(receipt) { receipt?.let(::receiptLines).orEmpty() }
    val selectedStore = stores.firstOrNull { !it.deleted && it.name == store }
    val ready = receipt != null && selectedStore != null && receiptDateMillis(receipt.date) != null &&
        runCatching { resolvedReceiptImportLines(receipt, units.toMap()) }.isSuccess
    val plan = catalogPlan?.takeIf { it.receiptKey == receipt?.key && it.store == store && it.units == units.toMap() }
    val resolved = plan != null && plan.lines.indices.all { selections[it] != null }
    val chosenUnits = units.toMap()
    LaunchedEffect(receipt?.key, store, chosenUnits, ready, catalogRetry) {
        if (!ready || receipt == null) return@LaunchedEffect
        if (plan != null) return@LaunchedEffect
        busy = true; issue = null
        selections.clear()
        catalogPlan = null
        try {
            val prepared = viewModel.prepareReceiptCatalog(receipt, store, chosenUnits)
            prepared.lines.forEachIndexed { index, match ->
                val suggested = match.suggested ?: RECEIPT_NEW_PRODUCT.takeIf {
                    match.options.isEmpty() && match.allowCreate && !match.lookupFailed
                }
                if (suggested != null) selections[index] = suggested
            }
            catalogPlan = prepared
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { issue = e.message?.take(200) ?: "Не удалось сопоставить товары" }
        finally { busy = false }
    }
    BackHandler { if (!busy) onBack() }
    Column(Modifier.fillMaxSize().background(p.background).navigationBarsPadding()) {
        SubScreenHeader("Импорт чека", { if (!busy) onBack() })
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (busy) item { FreshCutLoading("Обработка чека…", compact = true) }
            if (receipt == null) item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Создайте завершённый поход из кассового чека любого магазина. Текущий список не изменится.", color = p.textSecondary, style = UiTextStyles.body)
                    ReceiptQrActions(tokenAvailable, busy, qr.isNotBlank(), { scanner = true }, { fetch(qr) })
                }
            } else {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                        Text(receiptStoreDisplayName(receipt.seller, selectedStore), color = p.text, style = UiTextStyles.receiptTitle)
                        Text(formatUiReceiptDate(receipt.date), color = p.textSecondary, style = UiTextStyles.bodySmall)
                        StoreSelectField(stores, selectedStore, { store = it?.name.orEmpty(); storeChosenManually = true; aliasIssue = null },
                            onCreate = viewModel::createStore, allowUnspecified = false,
                            suggestedName = receiptStoreBrand(receipt.seller).orEmpty(),
                            displayName = ::receiptStoreDisplayName)
                        if (selectedStore != null && mappedStoreId != selectedStore.id &&
                            receiptStoreBrand(receipt.seller) == null && receiptNameKey(receipt.seller).isNotBlank()) {
                            Text("Продавец: ${receipt.seller}", color = p.textSecondary, style = UiTextStyles.caption)
                            FreshCutSecondaryButton(if (aliasBusy) "Сохранение…" else "Запомнить магазин для следующих чеков", {
                                aliasBusy = true; aliasIssue = null
                                val chosen = selectedStore
                                scope.launch {
                                    try {
                                        val error = viewModel.rememberReceiptStoreAlias(receipt.seller, chosen)
                                        if (document?.key == receipt.key) {
                                            aliasIssue = error
                                            if (error == null) mappedStoreId = chosen.id
                                        }
                                    } finally { aliasBusy = false }
                                }
                            }, enabled = !aliasBusy && !busy)
                            SheetFormError(aliasIssue)
                        }
                        FreshCutDetailLine("Итого по чеку", receiptMoney(receipt.total))
                        if (selectedStore == null) Text("Выберите или добавьте магазин", color = p.textSecondary, style = UiTextStyles.bodySmall)
                    }
                }
                itemsIndexed(lines) { index, raw ->
                    val line = if (raw.unit == -1) raw.copy(unit = units[index] ?: -1) else raw
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val catalogName = plan?.lines?.getOrNull(index)?.options
                            ?.firstOrNull { it.key == selections[index] }?.name
                        Text(catalogName ?: line.name, color = p.text, fontWeight = FontWeight.SemiBold)
                        if (catalogName != null && catalogName != line.name)
                            Text("В чеке: " + line.name, color = p.textSecondary, style = UiTextStyles.caption)
                        Text(line.amount.stripTrailingZeros().toPlainString() + (if (line.unit == 11) " кг" else if (line.unit == 0) " шт." else " ед.") +
                            " × " + receiptMoney(line.price) + " = " + receiptMoney(line.sum), color = p.textSecondary, style = UiTextStyles.bodySmall)
                        if (raw.unit == -1) ProductUnitSelector(when (units[index]) { 0 -> 0; 11 -> 1; else -> -1 }, { units[index] = if (it == 0) 0 else 11 })
                        if (line.computedTotal() != line.sum) Text("Уточните единицу продажи или исходные данные", color = p.error, style = UiTextStyles.caption)
                        plan?.lines?.getOrNull(index)?.let { match ->
                            val choices = match.options.map { it.name + (it.price?.let { price -> " · " + formatUiMoney(price) } ?: "") + if (it.official) " · Каталог" else "" }
                            val ids = match.options.map { it.key } + if (match.allowCreate) listOf(RECEIPT_NEW_PRODUCT) else emptyList()
                            val labels = choices + if (match.allowCreate) listOf("Создать свой товар") else emptyList()
                            val selected = selections[index]
                            if (match.lookupFailed) Text("Каталог магазина недоступен. Проверьте выбранный товар или повторите поиск.", color = p.error, style = UiTextStyles.caption)
                            if (ids.isEmpty()) Text("Штрихкод уже есть в каталоге, но единица продажи отличается. Проверьте позицию.", color = p.error, style = UiTextStyles.caption)
                            else if (ids.size == 1 && selected == null) FreshCutSecondaryButton(labels.single(), {
                                selections[index] = ids.single()
                            }, enabled = !busy)
                            else FilterSelect("Привязка товара", ids.indexOf(selected).let { labels.getOrNull(it) } ?: "Выберите товар", labels) { option ->
                                if (!busy) ids.getOrNull(option)?.let { selections[index] = it }
                            }
                        }
                    }
                }
                if (plan != null) item {
                    FreshCutSecondaryButton("Повторить поиск товаров", {
                        catalogPlan = null; selections.clear(); issue = null; catalogRetry++
                    }, enabled = !busy)
                }
                item { FreshCutSecondaryButton("Выбрать другой чек", { document = null; qr = ""; units.clear(); catalogPlan = null; selections.clear() }, enabled = !busy) }
            }
            issue?.let { error -> item { SheetFormError(error) } }
        }
        if (receipt != null) Column(Modifier.padding(20.dp)) {
            SheetActionButton(enabled = ready && !busy && (plan == null || resolved), onClick = {
                if (plan != null) confirm = true else catalogRetry++
            }) { Text(if (plan == null) "Повторить поиск товаров" else "Создать архив · ${receiptMoney(receipt.total)}") }
        }
    }
    if (scanner) ReceiptQrSheet(onDismiss = { scanner = false }, onCode = { scanner = false; fetch(it) })
    if (confirm && receipt != null && plan != null && resolved) AppSheet(onDismissRequest = { confirm = false }, containerColor = p.sheet,
        title = { SheetHeader("Создать архив?") },
        text = { Text("${receiptStoreDisplayName(store)}\n${formatUiCount(lines.size, "позиция", "позиции", "позиций")} · ${receiptMoney(receipt.total)}", color = p.text) },
        confirmButton = { SheetActionButton(onClick = {
            confirm = false
            busy = true; issue = null
            scope.launch {
                try { onCreated(viewModel.createArchiveFromReceipt(receipt, store, units.toMap(), plan, selections.toMap())) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { issue = e.message?.take(200) ?: "Не удалось создать архив" }
                finally { busy = false }
            }
        }) { Text("Создать") } })
}
