package com.mok.buylist.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mok.buylist.data.*
import com.mok.buylist.ui.theme.LocalPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ReceiptCreateScreen(viewModel: ShoppingViewModel, onBack: () -> Unit, onCreated: (ReceiptArchiveResult) -> Unit) {
    val p = LocalPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var document by remember { mutableStateOf<ReceiptDocument?>(null) }
    var scanner by remember { mutableStateOf(false) }
    var tokenSettings by remember { mutableStateOf(false) }
    var tokenAvailable by remember { mutableStateOf(false) }
    var qr by remember { mutableStateOf("") }
    var store by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    val units = remember { mutableStateMapOf<Int, Int>() }
    val stores by viewModel.stores.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        try { tokenAvailable = viewModel.hasReceiptApiToken() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { issue = "Проверьте настройки API" }
    }
    fun accept(receipt: ReceiptDocument) {
        document = receipt
        store = stores.firstOrNull { it.name.equals(receipt.seller, true) }?.name ?: receipt.seller.take(100)
        units.clear()
    }
    fun fetch(code: String) {
        qr = code
        val parsed = parseFiscalQr(code) ?: return
        if (!tokenAvailable) { tokenSettings = true; return }
        scope.launch {
            busy = true; issue = null
            try { accept(viewModel.fetchReceipt(parsed)) }
            catch (e: CancellationException) { throw e }
            catch (e: ReceiptApiException) { issue = e.message }
            catch (_: Exception) { issue = "Не удалось получить чек. Попробуйте ещё раз" }
            finally { busy = false }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !busy) scope.launch {
            busy = true; issue = null
            try {
                val receipt = withContext(Dispatchers.IO) {
                    val input = context.contentResolver.openInputStream(uri) ?: error("Файл недоступен")
                    input.use {
                        val out = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val n = it.read(buffer)
                            if (n < 0) break
                            require(out.size() + n <= 2_000_000) { "Слишком большой файл" }
                            out.write(buffer, 0, n)
                        }
                        parseReceiptJson(out.toString("UTF-8").removePrefix("\uFEFF"))
                    }
                }
                accept(receipt)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { issue = e.message?.take(200) ?: "Не удалось прочитать чек" }
            finally { busy = false }
        }
    }
    val receipt = document
    val lines = remember(receipt) { receipt?.let(::receiptLines).orEmpty() }
    val ready = receipt != null && store.isNotBlank() && receiptDateMillis(receipt.date) != null &&
        runCatching { resolvedReceiptImportLines(receipt, units.toMap()) }.isSuccess
    BackHandler { if (!busy) onBack() }
    Column(Modifier.fillMaxSize().background(p.background).navigationBarsPadding()) {
        SubScreenHeader("Импорт чека", { if (!busy) onBack() })
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (busy) item { FreshCutLoading("Обработка чека…", compact = true) }
            if (receipt == null) item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Создайте завершённый поход из кассового чека любого магазина. Текущий список не изменится.", color = p.textSecondary, fontSize = 14.sp)
                    SheetActionButton(enabled = !busy, onClick = { scanner = true }) { Text("Сканировать QR чека") }
                    if (qr.isNotBlank()) FreshCutSecondaryButton("Получить чек", { fetch(qr) }, enabled = !busy)
                    FreshCutSecondaryButton(if (tokenAvailable) "Настройки API" else "Подключить API", { tokenSettings = true }, enabled = !busy)
                    FreshCutSecondaryButton("Импортировать JSON", { picker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }, enabled = !busy)
                    FreshCutSecondaryButton("Проверка чека в браузере", {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://proverkacheka.com/"))) }
                    }, enabled = !busy)
                }
            } else {
                item {
                    Text(receipt.seller, color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                    Text(receipt.date, color = p.textSecondary, fontSize = 13.sp)
                    SheetTextField(store, { store = it.take(100) }, "Магазин")
                    if (stores.isNotEmpty()) FreshCutSegments(stores.map { it.name }, stores.indexOfFirst { it.name == store }, { store = stores[it].name })
                    FreshCutDetailLine("Итого по чеку", receiptMoney(receipt.total))
                    Text("Новые товары будут сохранены в каталоге выбранного магазина. Штрихкоды можно привязать после импорта.", color = p.textSecondary, fontSize = 13.sp)
                }
                itemsIndexed(lines) { index, raw ->
                    val line = if (raw.unit == -1) raw.copy(unit = units[index] ?: -1) else raw
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(line.name, color = p.text, fontWeight = FontWeight.SemiBold)
                        Text(line.amount.stripTrailingZeros().toPlainString() + (if (line.unit == 11) " кг" else if (line.unit == 0) " шт." else " ед.") +
                            " × " + receiptMoney(line.price) + " = " + receiptMoney(line.sum), color = p.textSecondary, fontSize = 13.sp)
                        if (raw.unit == -1) FreshCutSegments(listOf("Штучный", "Весовой"), when (units[index]) { 0 -> 0; 11 -> 1; else -> -1 }, { units[index] = if (it == 0) 0 else 11 })
                        if (line.computedTotal() != line.sum) Text("Уточните единицу продажи или исходные данные", color = p.error, fontSize = 12.sp)
                    }
                }
                item { FreshCutSecondaryButton("Выбрать другой чек", { document = null; qr = ""; units.clear() }, enabled = !busy) }
            }
            issue?.let { error -> item { Text(error, color = p.error, fontSize = 13.sp) } }
        }
        if (receipt != null) Column(Modifier.padding(20.dp)) {
            SheetActionButton(enabled = ready && !busy, onClick = { confirm = true }) { Text("Создать архив · ${receiptMoney(receipt.total)}") }
        }
    }
    if (scanner) ReceiptQrSheet(onDismiss = { scanner = false }, onCode = { scanner = false; fetch(it) })
    if (tokenSettings) ReceiptApiSettingsSheet(tokenAvailable, onDismiss = { tokenSettings = false },
        onOpenService = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://proverkacheka.com/"))) },
        onSave = { viewModel.saveReceiptApiToken(it); tokenAvailable = true },
        onRemove = { viewModel.removeReceiptApiToken(); tokenAvailable = false })
    if (confirm && receipt != null) AppSheet(onDismissRequest = { confirm = false }, containerColor = p.sheet,
        title = { SheetHeader("Создать архив?") },
        text = { Text("$store\n${lines.size} позиций · ${receiptMoney(receipt.total)}", color = p.text) },
        confirmButton = { SheetActionButton(onClick = {
            confirm = false
            scope.launch {
                busy = true; issue = null
                try { onCreated(viewModel.createArchiveFromReceipt(receipt, store, units.toMap())) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { issue = e.message?.take(200) ?: "Не удалось создать архив" }
                finally { busy = false }
            }
        }) { Text("Создать") } })
}
