package com.mok.buylist.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mok.buylist.data.*
import com.mok.buylist.ui.theme.LocalPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ReceiptMissingProductSheet(line: ReceiptLine, viewModel: ShoppingViewModel, onDismiss: () -> Unit,
    onAdd: suspend (LentaProduct?, String?, String?, String, Boolean) -> String?) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    var query by remember(line) { mutableStateOf(line.barcode.ifBlank { line.name }) }
    var name by remember(line) { mutableStateOf(line.name.take(200)) }
    var barcode by remember(line) { mutableStateOf(line.barcode) }
    var weighted by remember(line) { mutableStateOf(line.weighted) }
    var custom by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<LentaProduct?>(null) }
    var selectedOwn by remember { mutableStateOf<CustomProduct?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val own by viewModel.customProducts.collectAsStateWithLifecycle()
    val aliases by viewModel.customBarcodes.collectAsStateWithLifecycle()
    val matchingOwn = remember(query, own, aliases) { own.filter { row -> !row.deleted &&
        (matchesProductSearch(row.name, "", query) || (query.isNotBlank() &&
            (row.barcode == query || aliases.any { !it.deleted && it.productId == row.id && it.code == query }))) }.take(10) }
    fun submit() {
        if (busy) return
        scope.launch {
            busy = true; error = null
            try { error = onAdd(selected, selectedOwn?.id, if (custom) name else null, if (custom) barcode else "", weighted) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "Не удалось добавить товар" }
            finally { busy = false }
        }
    }
    AppSheet(onDismissRequest = { if (!busy) onDismiss() }, containerColor = p.sheet,
        title = { SheetHeader("Добавить покупку из чека") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(line.name, color = p.text, fontSize = 15.sp)
                Text("Добавляйте только если этой покупки действительно нет в архиве.", color = p.textSecondary, fontSize = 12.sp)
                Text(line.amount.toPlainString() + " × " + formatUiMoney(line.price) + " = " + formatUiMoney(line.sum), color = p.textSecondary, fontSize = 13.sp)
                if (line.unit == -1) FreshCutSegments(listOf("Штучный", "Весовой"), if (weighted) 1 else 0, { weighted = it == 1 })
                if (custom) {
                    SheetTextField(name, { name = it.take(200) }, "Название")
                    SheetTextField(barcode, { barcode = it.take(14) }, "Штрихкод")
                    FreshCutSecondaryButton("Найти существующий товар", { custom = false })
                } else if (selected != null || selectedOwn != null) {
                    Text(selected?.name ?: selectedOwn?.name.orEmpty(), color = p.text)
                    FreshCutSecondaryButton("Выбрать другой товар", { selected = null; selectedOwn = null })
                } else {
                    SheetTextField(query, { query = it.take(200) }, "Название или штрихкод")
                    FreshCutSecondaryButton("Создать свой товар", { custom = true })
                    if (matchingOwn.isNotEmpty()) {
                        Text("Свои товары", color = p.textSecondary, fontSize = 13.sp)
                        matchingOwn.take(3).forEach { product ->
                            FreshCutSecondaryButton(product.name, { selectedOwn = product })
                        }
                    }
                    LentaSuggestions(query, Modifier.height(300.dp), onAdd = { selected = it }, onSettings = { settings = true })
                }
                error?.let { Text(it, color = p.error, fontSize = 13.sp) }
            }
        },
        confirmButton = { SheetActionButton(enabled = !busy && (selected != null || selectedOwn != null || (custom && name.isNotBlank())), onClick = ::submit) { Text("Добавить в архив") } })
    if (settings) LentaSettings { settings = false }
}
