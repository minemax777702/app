package com.mok.buylist.ui

import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mok.buylist.R
import com.mok.buylist.lentaCatalog
import com.mok.buylist.data.LentaProduct
import com.mok.buylist.data.CustomProductBarcode
import com.mok.buylist.data.CustomProduct
import com.mok.buylist.data.matchesProductName
import com.mok.buylist.data.validProductBarcode
import com.mok.buylist.ui.theme.LocalPalette
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope

private val Recording = Color(0xFFD93A3A)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddItemSheet(
    viewModel: ShoppingViewModel,
    onQueryChange: (String) -> Unit,
    onAdd: (LentaProduct, (Boolean) -> Unit) -> Unit,
    onAddMagnit: (com.mok.buylist.data.MagnitProduct, (Boolean, String?) -> Unit) -> Unit,
    customProducts: List<CustomProduct>,
    customBarcodes: List<CustomProductBarcode>,
    onAddCustom: (CustomProduct, (Boolean) -> Unit) -> Unit,
    onCreateCustom: (String, String, Long?, Boolean, (Boolean) -> Unit) -> Unit,
    onDismiss: () -> Unit,
) {
    val p = LocalPalette.current
    val catalogSearch = rememberCatalogSearchSession()
    val familyIndex = rememberShoppingFamilies(viewModel)
    var selectedFamily by rememberSaveable { mutableStateOf<String?>(null) }
    var text by rememberSaveable { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }
    var addressOpen by rememberSaveable { mutableStateOf(false) }
    var scannedCode by remember { mutableStateOf<String?>(null) }
    var createOpen by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newBarcode by remember { mutableStateOf("") }
    val lenta = LocalContext.current.lentaCatalog
    val scope = rememberCoroutineScope()
    fun showHeard(name: String) {
        text = name
        onQueryChange(name)
    }
    val voice = rememberVoiceInput(
        // Пока человек говорит, показываем услышанное как есть, но с заглавной буквы.
        onPartial = { heard -> showHeard(heard.trim().replaceFirstChar { it.uppercase() }) },
        // Распознанная фраза служит поисковым запросом; товар выбирается из результатов «Ленты».
        onFinal = { heard -> showHeard(heard.firstOrNull().orEmpty().trim().replaceFirstChar { it.uppercase() }) },
    )
    val activity = androidx.activity.compose.LocalActivity.current as? MainActivity
    val context = LocalContext.current
    LaunchedEffect(voice.message) {
        voice.message?.let { activity?.notifyUser(context.getString(it)) }
    }
    DisposableEffect(Unit) { onDispose { onQueryChange("") } }

    suspend fun saveLenta(product: LentaProduct, scannedBarcode: String?) {
        val saved = lenta.savedProduct(product.id)
        if (saved == null || product.fetchedAt > saved.fetchedAt || !scannedBarcode.isNullOrBlank())
            lenta.savePrepared(product, scannedBarcode)
    }

    ProductPickerSheet(onDismiss = onDismiss, title = stringResource(R.string.add_title)) { dismissKeyboard ->



            ProductSearch(
                value = text,
                onValueChange = {
                    text = it
                    selectedFamily = null
                    scannedCode = null
                    onQueryChange(it)
                },
                hint = stringResource(R.string.add_hint),
                compactActions = true,
                capitalization = KeyboardCapitalization.Sentences,
                onSearch = { dismissKeyboard() },
                trailing = {
                    IconButton(onClick = { dismissKeyboard(); voice.toggle() }, enabled = voice.available,
                        modifier = Modifier.size(UiMetrics.touchTarget)) {
                        Icon(painterResource(if (voice.listening) R.drawable.ic_close else R.drawable.ic_mic),
                            if (voice.listening) "Остановить запись" else "Голосовой поиск",
                            Modifier.size(24.dp), tint = p.text)
                    }
                    IconButton(onClick = { dismissKeyboard(); scanning = true },
                        modifier = Modifier.size(UiMetrics.touchTarget)) {
                        Icon(painterResource(R.drawable.ic_scan_barcode), "Сканировать штрихкод",
                            Modifier.size(24.dp), tint = p.text)
                    }
                },
            )
            if (voice.listening) {
                ListeningIndicator(voice.levels)
                Spacer(Modifier.weight(1f))
            }

            val localIndex = remember(customProducts, customBarcodes) {
                LocalProductSearchIndex(customProducts, customBarcodes)
            }
            val matches = remember(localIndex, text) { localIndex.search(text) }
            val customRows = remember(matches) { matches.map { ProductSearchRow.custom(it) } }
            if (!voice.listening) {
                if (text.isBlank()) {
                    Text("Введите название или штрихкод", color = p.textSecondary, fontSize = 13.sp)
                    CatalogSearchSourceMenu(catalogSearch)
                    Spacer(Modifier.weight(1f))
                } else if (familyIndex.family(selectedFamily.orEmpty()) != null) {
                    val family = familyIndex.family(selectedFamily.orEmpty())!!
                    FreshCutListRow(R.drawable.ic_package, family.title, "Вернуться к результатам", onClick = { selectedFamily = null })
                    FamilyVariantList(family, Modifier.weight(1f)) { row ->
                        dismissKeyboard()
                        row.custom?.let { product ->
                            onAddCustom(product) { added ->
                                activity?.notifyUser(if (added) "Добавлено в список" else "Уже в списке")
                                if (added) { selectedFamily = null; text = ""; onQueryChange(""); scannedCode = null }
                            }
                        } ?: row.lenta?.let { product ->
                            onAdd(product) { added ->
                                activity?.notifyUser(if (added) "Добавлено в список" else "Уже в списке")
                                if (added) { selectedFamily = null; text = ""; onQueryChange(""); scannedCode = null }
                            }
                        }
                    }
                } else {
                    FamilySearchResults(familyIndex, text) { family -> dismissKeyboard(); selectedFamily = family.key }
                    LentaSuggestions(
                    query = text,
                    modifier = Modifier.weight(1f),
                    hasOtherResults = matches.isNotEmpty(),
                    customResults = customRows,
                    preferLocal = true,
                    autoSearchStores = true,
                    groupByOrigin = true,
                    session = catalogSearch,
                    onMagnit = { product ->
                        dismissKeyboard()
                        onAddMagnit(product) { added, issue ->
                            activity?.notifyUser(if (added) "Добавлено в список" else issue ?: "Не удалось добавить товар")
                            if (added) { text = ""; onQueryChange(""); scannedCode = null }
                        }
                    },
                    customContent = { row, comparison ->
                        LocalProductResultRow(row, comparison) { custom ->
                            dismissKeyboard()
                            onAddCustom(custom) { added ->
                                activity?.notifyUser(if (added) "Добавлено в список" else "Уже в списке")
                                if (added) { text = ""; onQueryChange(""); scannedCode = null }
                            }
                        }
                    },
                    onSettings = { dismissKeyboard(); addressOpen = true },
                    onAdd = { product ->
                        dismissKeyboard()
                        scope.launch {
                            val chosen = if ((product.ean.isBlank() || product.ean == "null") && scannedCode == text) product.copy(ean = text) else product
                            saveLenta(chosen, scannedCode?.takeIf { it == text }
                                 ?: text.trim().takeIf { validProductBarcode(it) &&
                                     lenta.barcodeAliases(product.id).any { alias ->
                                         com.mok.buylist.sync.possiblePackagingBarcodeMatch(alias, it)
                                     } })
                            onAdd(chosen) { added ->
                                activity?.notifyUser(if (added) "Добавлено в список" else "Уже в списке")
                                if (added) { text = ""; scannedCode = null; onQueryChange("") }
                            }
                        }
                    },
                )
                }
                TextButton(onClick = {
                    dismissKeyboard()
                    newName = if (scannedCode == text) "" else text
                    newBarcode = scannedCode.orEmpty()
                    createOpen = true
                }, modifier = Modifier.align(Alignment.End)) {
                    Text("Добавить вручную", color = p.textSecondary)
                }
            }
    }
    if (addressOpen) LentaSettings { addressOpen = false }
    if (createOpen) {
        CustomProductCreationSheet(
            initialName = newName,
            initialBarcode = newBarcode,
            onCreate = onCreateCustom,
            onChooseLenta = { product, onResult ->
                onAdd(product) { added ->
                    onResult(added)
                    if (added) activity?.notifyUser("Добавлен товар Ленты")
                }
            },
            onDismiss = { createOpen = false },
            onCreated = {
                createOpen = false
                text = ""
                scannedCode = null
                onQueryChange("")
                activity?.notifyUser("Товар добавлен")
            },
        )
    }
    if (scanning) BarcodeScannerSheet(onDismiss = { scanning = false }, onCode = { code ->
        scanning = false
        selectedFamily = null
        text = code
        scannedCode = code
        onQueryChange(code)

    })

}

@Composable
private fun ListeningIndicator(levels: List<Float>) {
    val p = LocalPalette.current
    Column(
        Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier.height(64.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            levels.forEach { level ->
                val barHeight by animateDpAsState(12.dp + 46.dp * level, tween(120), label = "bar")
                Box(
                    Modifier
                        .width(5.dp)
                        .height(barHeight)
                        .clip(RoundedCornerShape(3.dp))
                        .background(p.accent.copy(alpha = 0.35f + 0.65f * level)),
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(Recording))
            Text(
                stringResource(R.string.voice_listening),
                color = p.chipText,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}
