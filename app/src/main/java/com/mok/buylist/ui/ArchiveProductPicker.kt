package com.mok.buylist.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.Text
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mok.buylist.R
import com.mok.buylist.data.*
import com.mok.buylist.sync.barcodeSearchMatches
import com.mok.buylist.ui.theme.LocalPalette

/** Единый поиск для ручной покупки и отсутствующей позиции кассового чека. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ArchiveProductPicker(
    viewModel: ShoppingViewModel,
    initialQuery: String,
    initialName: String = "",
    onLenta: (LentaProduct) -> Unit,
    onCustom: (CustomProduct) -> Unit,
    onNew: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val p = LocalPalette.current
    var query by rememberSaveable { mutableStateOf(initialQuery) }
    var scanner by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    val products by viewModel.customProducts.collectAsStateWithLifecycle()
    val barcodes by viewModel.customBarcodes.collectAsStateWithLifecycle()
    val matches = remember(query, products, barcodes) {
        val q = query.trim()
        if (q.length < 2) emptyList() else products.filter { product ->
            !product.deleted && ((!isBarcodeSearch(q) && matchesProductSearch(product.name, "", q)) ||
                barcodes.any { !it.deleted && it.productId == product.id && barcodeSearchMatches(it.code, q) } ||
                (product.barcode.isNotBlank() && barcodeSearchMatches(product.barcode, q) &&
                    barcodes.none { it.deleted && it.productId == product.id && it.code == product.barcode }))
        }
    }
    AppModalSheet(onDismissRequest = onDismiss, containerColor = p.sheet, sheetGesturesEnabled = false) {
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        fun hideKeyboard() { focus.clearFocus(force = true); keyboard?.hide() }
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.98f).imePadding().navigationBarsPadding()
            .padding(horizontal = 20.dp).padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SheetHeader("Выбрать товар")
            ProductSearch(query, { query = it.take(200) }, hint = "Название или штрихкод",
                compactActions = true, onSearch = { hideKeyboard() },
                trailing = { FreshCutToolbarAction(R.drawable.ic_scan_barcode, "Сканировать штрихкод", {
                    hideKeyboard(); scanner = true
                }, quiet = true) })
            if (query.trim().length < 2) {
                Text("Введите название или штрихкод", color = p.textSecondary, fontSize = 13.sp)
                Spacer(Modifier.weight(1f))
            } else {
                LentaSuggestions(query, Modifier.weight(1f),
                    onAdd = { hideKeyboard(); onLenta(it) },
                    onSettings = { hideKeyboard(); settings = true },
                    hasOtherResults = matches.isNotEmpty(), preferLocal = true,
                    customResults = matches.map { ProductSearchRow.custom(it) },
                    customContent = { row ->
                        row.custom?.let { product ->
                            FreshCutListRow(R.drawable.ic_package, product.name,
                                if (product.isWeighted) "Весовой товар" else "Свой товар",
                                value = row.price?.let(::formatUiMoney), onClick = { hideKeyboard(); onCustom(product) })
                        }
                    },
                    onUserScroll = { hideKeyboard() },
                    emptyFooter = {
                        FreshCutSecondaryButton("Создать свой товар", {
                            hideKeyboard()
                            val value = query.trim()
                            onNew(if (isBarcodeSearch(value)) initialName else value,
                                value.takeIf(::validProductBarcode).orEmpty())
                        })
                    })
            }
        }
    }
    if (scanner) BarcodeScannerSheet(onDismiss = { scanner = false }, onCode = { query = it; scanner = false })
    if (settings) LentaSettings { settings = false }
}
