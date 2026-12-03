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
    val catalogSearch = rememberCatalogSearchSession()
    val activity = androidx.activity.compose.LocalActivity.current as? MainActivity
    var query by rememberSaveable { mutableStateOf(initialQuery) }
    var scanner by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    val products by viewModel.customProducts.collectAsStateWithLifecycle()
    val barcodes by viewModel.customBarcodes.collectAsStateWithLifecycle()
    val localIndex = remember(products, barcodes) { LocalProductSearchIndex(products, barcodes) }
    val matches = remember(localIndex, query) { localIndex.search(query, minLength = 2) }
    val customRows = remember(matches) { matches.map { ProductSearchRow.custom(it) } }
    ProductPickerSheet(onDismiss = onDismiss, title = "Выбрать товар") { hideKeyboard ->

            ProductSearch(query, { query = it.take(200) }, hint = "Название или штрихкод",
                compactActions = true, onSearch = { hideKeyboard() },
                trailing = { FreshCutToolbarAction(R.drawable.ic_scan_barcode, "Сканировать штрихкод", {
                    hideKeyboard(); scanner = true
                }, quiet = true) })
            CatalogSearchSourceMenu(catalogSearch)
            if (query.trim().length < 2) {
                Text("Введите название или штрихкод", color = p.textSecondary, fontSize = 13.sp)
                Spacer(Modifier.weight(1f))
            } else {
                LentaSuggestions(query, Modifier.weight(1f),
                    onAdd = { hideKeyboard(); onLenta(it) },
                    onSettings = { hideKeyboard(); settings = true },
                    hasOtherResults = matches.isNotEmpty(), preferLocal = true,
                    customResults = customRows,
                    session = catalogSearch,
                    onMagnit = { product ->
                        hideKeyboard()
                        viewModel.importMagnitProduct(product, false) { saved, _, issue ->
                            when {
                                saved?.custom != null -> onCustom(saved.custom)
                                saved?.lenta != null -> onLenta(saved.lenta)
                                else -> activity?.notifyUser(issue ?: "Не удалось сохранить товар")
                            }
                        }
                    },
                    customContent = { row, comparison ->
                        LocalProductResultRow(row, comparison) { product -> hideKeyboard(); onCustom(product) }
                    },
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
    if (scanner) BarcodeScannerSheet(onDismiss = { scanner = false }, onCode = { query = it; scanner = false })
    if (settings) LentaSettings { settings = false }
}
