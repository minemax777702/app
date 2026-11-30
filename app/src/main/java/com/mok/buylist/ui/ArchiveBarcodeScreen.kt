package com.mok.buylist.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mok.buylist.data.*
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.ui.theme.UiTextStyles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ArchiveBarcodeScreen(archive: ArchivedList, viewModel: ShoppingViewModel, onBack: () -> Unit) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    val own by viewModel.customBarcodes.collectAsStateWithLifecycle()
    val lenta by viewModel.lenta.barcodeRows.collectAsStateWithLifecycle()
    val stores by viewModel.stores.collectAsStateWithLifecycle()
    val events = remember(archive.events) {
        archive.events.mapNotNull(::decodePurchaseEvent)
            .filter { it.customProductId.isNotBlank() || it.productId != null }
            .distinctBy { if (it.customProductId.isNotBlank()) "custom:" + it.customProductId else "lenta:" + it.productId }
    }
    val ownCodes = remember(own) { own.filterNot { it.deleted }.groupBy({ it.productId }, { it.code }) }
    val lentaCodes = remember(lenta) { lenta.filterNot { it.deleted }.groupBy({ it.productId }, { it.code }) }
    fun codes(event: PurchaseEvent): List<String> = if (event.customProductId.isNotBlank())
        ownCodes[event.customProductId].orEmpty()
    else event.productId?.let { lentaCodes[it] }.orEmpty()
    var onlyMissing by remember { mutableStateOf(true) }
    var selected by remember { mutableStateOf<PurchaseEvent?>(null) }
    var pending by remember { mutableStateOf<Pair<PurchaseEvent, String>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    BackHandler { if (!busy) onBack() }
    Column(Modifier.fillMaxSize().background(p.background).navigationBarsPadding()) {
        SubScreenHeader("Штрихкоды товаров", { if (!busy) onBack() })
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Text("Без штрихкода: ${events.count { codes(it).isEmpty() }} из ${events.size}", color = p.text, fontWeight = FontWeight.SemiBold)
                FreshCutSegments(listOf("Без штрихкода", "Все товары"), if (onlyMissing) 0 else 1, { onlyMissing = it == 0 })
            }
            items(events.filter { !onlyMissing || codes(it).isEmpty() }, key = { it.id }) { event ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(event.name, color = p.text, fontWeight = FontWeight.SemiBold)
                    Text(purchaseStoreName(event, stores).orEmpty(), color = p.textSecondary, style = UiTextStyles.caption)
                    Text(codes(event).joinToString("\n").ifBlank { "Штрихкод не указан" }, color = p.textSecondary, style = UiTextStyles.bodySmall)
                    FreshCutSecondaryButton("Добавить штрихкод", { selected = event }, enabled = !busy)
                }
            }
            if (onlyMissing && events.none { codes(it).isEmpty() }) item { Text("Все товары имеют штрихкод", color = p.textSecondary) }
            message?.let { issue -> item { Text(issue, color = p.text, style = UiTextStyles.bodySmall) } }
        }
    }
    selected?.let { event -> BarcodeScannerSheet(onDismiss = { selected = null }, onCode = { code ->
        selected = null; pending = event to code
    }) }
    pending?.let { (event, code) -> AppSheet(onDismissRequest = { pending = null }, containerColor = p.sheet,
        title = { SheetHeader("Добавить штрихкод?") }, text = { Text(event.name + "\n" + code + "\nПредыдущие штрихкоды сохранятся.", color = p.text) },
        confirmButton = { SheetActionButton(onClick = {
            pending = null
            scope.launch {
                busy = true
                try { message = viewModel.addArchiveBarcode(event.id, code, archive) ?: "Штрихкод добавлен" }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { message = "Не удалось сохранить штрихкод" }
                finally { busy = false }
            }
        }) { Text("Добавить") } }) }
}
