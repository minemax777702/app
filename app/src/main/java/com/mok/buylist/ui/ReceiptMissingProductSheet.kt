package com.mok.buylist.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mok.buylist.data.*
import com.mok.buylist.ui.theme.LocalPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ReceiptMissingProductSheet(line: ReceiptLine, viewModel: ShoppingViewModel, onDismiss: () -> Unit, storeName: String = "",
    onAdd: suspend (LentaProduct?, String?, String?, String, Boolean) -> String?) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    var picker by remember(line) { mutableStateOf(true) }
    var name by remember(line) { mutableStateOf(line.name.take(200)) }
    var barcode by remember(line) { mutableStateOf(line.barcode) }
    var weighted by remember(line) { mutableStateOf(line.weighted) }
    var custom by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<LentaProduct?>(null) }
    var selectedOwn by remember { mutableStateOf<CustomProduct?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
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
    if (picker) {
        ArchiveProductPicker(viewModel, line.barcode.ifBlank { line.name }, initialName = line.name,
            onLenta = { selected = it; selectedOwn = null; custom = false; picker = false },
            onCustom = { selected = null; selectedOwn = it; custom = false; picker = false },
            onNew = { newName, newCode ->
                selected = null; selectedOwn = null; custom = true
                name = newName.ifBlank { line.name }; barcode = newCode.ifBlank { line.barcode }; picker = false
            },
            onDismiss = { if (selected == null && selectedOwn == null && !custom) onDismiss() else picker = false })
        return
    }
    AppSheet(onDismissRequest = { if (!busy) onDismiss() }, required = busy, containerColor = p.sheet,
        title = { SheetHeader("Добавить покупку из чека") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(line.name, color = p.text, fontSize = 15.sp)
                if (storeName.isNotBlank()) FreshCutDetailLine("Магазин", storeName)
                Text("Добавляйте только если этой покупки действительно нет в архиве.", color = p.textSecondary, fontSize = 12.sp)
                Text(line.amount.toPlainString() + " × " + formatUiMoney(line.price) + " = " + formatUiMoney(line.sum), color = p.textSecondary, fontSize = 13.sp)
                if (line.unit == -1) FreshCutSegments(listOf("Штучный", "Весовой"), if (weighted) 1 else 0, { weighted = it == 1 })
                if (custom) {
                    SheetTextField(name, { name = it.take(200) }, "Название")
                    SheetTextField(barcode, { barcode = it.take(14) }, "Штрихкод")
                } else {
                    Text(selected?.name ?: selectedOwn?.name.orEmpty(), color = p.text)
                }
                FreshCutSecondaryButton("Выбрать другой товар", { picker = true }, enabled = !busy)
                error?.let { Text(it, color = p.error, fontSize = 13.sp) }
            }
        },
        confirmButton = { SheetActionButton(enabled = !busy && (selected != null || selectedOwn != null || (custom && name.isNotBlank())), onClick = ::submit) { Text("Добавить в архив") } })
}
