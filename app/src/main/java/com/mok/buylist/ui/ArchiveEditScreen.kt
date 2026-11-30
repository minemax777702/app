package com.mok.buylist.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import com.mok.buylist.R
import androidx.compose.ui.Modifier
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
internal fun ArchiveEditScreen(initial: ArchivedList, viewModel: ShoppingViewModel, onBack: () -> Unit, initialMissingBarcodes: Boolean = false) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    val archives by viewModel.archive.collectAsStateWithLifecycle()
    val stores by viewModel.stores.collectAsStateWithLifecycle()
    val archive = archives.firstOrNull { it.uid == initial.uid } ?: initial
    val events = archive.events.mapNotNull(::decodePurchaseEvent)
    val own by viewModel.customBarcodes.collectAsStateWithLifecycle()
    val lenta by viewModel.lenta.barcodeRows.collectAsStateWithLifecycle()
    fun hasProduct(event: PurchaseEvent) = event.customProductId.isNotBlank() || event.productId != null
    fun codes(event: PurchaseEvent): List<String> = if (event.customProductId.isNotBlank())
        own.filter { !it.deleted && it.productId == event.customProductId }.map { it.code }
    else if (event.productId != null) lenta.filter { !it.deleted && it.productId == event.productId }.map { it.code }
    else emptyList()
    val products = events.filter(::hasProduct).distinctBy { if (it.customProductId.isNotBlank()) "custom:" + it.customProductId else "lenta:" + it.productId }
    val missing = products.count { codes(it).isEmpty() }
    var onlyMissing by rememberSaveable(initial.uid) { mutableStateOf(initialMissingBarcodes) }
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
        FreshCutTabs(listOf("Все покупки", "Без штрихкода"), if (onlyMissing) 1 else 0,
            { if (!busy) onlyMissing = it == 1 }, Modifier.padding(horizontal = 20.dp))
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                FreshCutDetailLine("Итого", receiptMoney(archivedPurchaseTotal(archive).kopecks))
                Text("Без штрихкода: $missing из ${products.size}", color = p.textSecondary, fontSize = 13.sp)
            }
            items(if (onlyMissing) products.filter { codes(it).isEmpty() } else events, key = { it.id }) { event ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(event.name, color = p.text, fontWeight = FontWeight.SemiBold)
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
            if (onlyMissing && missing == 0) item { Text("Все товары имеют штрихкод", color = p.textSecondary) }
            message?.let { notice -> item { Text(notice, color = p.text, fontSize = 13.sp) } }
            if (events.size != archive.names.size) item { Text("Старые записи без сведений о покупке не редактируются здесь.", color = p.textSecondary, fontSize = 12.sp) }
            error?.let { issue -> item { Text(issue, color = p.error, fontSize = 13.sp) } }
        }
        Column(Modifier.padding(20.dp)) {
            SheetActionButton(enabled = !busy, onClick = { adding = true }) { Text("Добавить покупку") }
        }
    }
    scanEvent?.let { event ->
        BarcodeScannerSheet(onDismiss = { scanEvent = null }, onCode = { code ->
            scanEvent = null; pendingBarcode = event to code
        })
    }
    pendingBarcode?.let { (event, code) ->
        AppSheet(onDismissRequest = { pendingBarcode = null }, containerColor = p.sheet,
            title = { SheetHeader("Добавить штрихкод?") },
            text = { Text(event.name + "\n" + code + "\nПредыдущие штрихкоды сохранятся.", color = p.text) },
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
        ArchivePurchaseEditor(event, stores, defaultStore = events.mapNotNull { purchaseStoreName(it, stores) }.distinct().singleOrNull().orEmpty(),
            onDismiss = { editing = null; adding = false },
            onSave = { name, code, store, price, quantity, grams ->
                val result = viewModel.editArchivePurchase(archive, event?.id, name, code, store, price, quantity, grams)
                if (result == null) { editing = null; adding = false }
                result
            })
    }
    deleting?.let { event -> AppSheet(onDismissRequest = { deleting = null }, containerColor = p.sheet,
        title = { SheetHeader("Удалить покупку?") }, text = { Text(event.name + "\nТовар останется в каталоге.", color = p.text) },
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

@Composable
private fun ArchivePurchaseEditor(event: PurchaseEvent?, stores: List<ShoppingStore>, defaultStore: String, onDismiss: () -> Unit,
    onSave: suspend (String, String, String, Long?, Int, Int?) -> String?) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(event?.name.orEmpty()) }
    var code by remember { mutableStateOf("") }
    var store by remember { mutableStateOf(purchaseStoreName(event, stores) ?: defaultStore) }
    var price by remember { mutableStateOf(event?.unitPrice?.let { BigDecimal.valueOf(it, 2).toPlainString() }.orEmpty()) }
    var weighted by remember { mutableStateOf(event?.weightGrams != null) }
    var quantity by remember { mutableStateOf(event?.quantity?.toString() ?: "1") }
    var weight by remember { mutableStateOf(event?.weightGrams?.let { BigDecimal.valueOf(it.toLong(), 3).toPlainString() } ?: "1") }
    var busy by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<String?>(null) }
    var scanner by remember { mutableStateOf(false) }
    val parsed = if (price.isBlank()) null else parsePriceKopecks(price)
    val grams = if (weighted && weight.isNotBlank()) parseWeightGrams(weight) else null
    val count = if (weighted) 1 else quantity.toIntOrNull()?.takeIf { it in 1..999 }
    val valid = name.isNotBlank() && store.isNotBlank() && (price.isBlank() || parsed != null) &&
        count != null && (!weighted || grams != null) && (code.isBlank() || validProductBarcode(code))
    AppSheet(onDismissRequest = { if (!busy) onDismiss() }, containerColor = p.sheet,
        title = { SheetHeader(if (event == null) "Добавить покупку" else "Редактировать покупку") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (event == null) {
                SheetTextField(name, { name = it.take(200) }, "Название")
                SheetTextField(code, { code = it.take(14) }, "Штрихкод (необязательно)")
                FreshCutSecondaryButton("Сканировать штрихкод", { scanner = true })
            } else Text(event.name, color = p.text, fontWeight = FontWeight.SemiBold)
            SheetTextField(store, { store = it.take(100) }, "Магазин")
            if (stores.isNotEmpty()) FreshCutSegments(stores.map { it.name }, stores.indexOfFirst { it.name == store }, { store = stores[it].name })
            FreshCutSegments(listOf("Штучный", "Весовой"), if (weighted) 1 else 0, { weighted = it == 1 })
            if (weighted) SheetTextField(weight, { weight = it.take(12) }, "Вес, кг")
            else SheetTextField(quantity, { quantity = it.take(3) }, "Количество, шт.")
            SheetTextField(price, { price = it.take(16) }, if (weighted) "Цена за кг" else "Цена за штуку")
            issue?.let { Text(it, color = p.error, fontSize = 13.sp) }
        } },
        confirmButton = { SheetActionButton(enabled = valid && !busy, onClick = {
            scope.launch {
                busy = true
                try { issue = onSave(name, code, store, parsed, checkNotNull(count), grams) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { issue = e.message?.take(200) ?: "Не удалось сохранить покупку" }
                finally { busy = false }
            }
        }) { Text("Сохранить") } })
    if (scanner) BarcodeScannerSheet(onDismiss = { scanner = false }, onCode = { code = it; scanner = false })
}
