package com.mok.buylist.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mok.buylist.R
import com.mok.buylist.ShoppingApp
import com.mok.buylist.lentaCatalog
import kotlinx.coroutines.launch
import com.mok.buylist.data.*
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.ui.theme.UiTextStyles
import kotlinx.coroutines.CancellationException

internal class CatalogSearchSession(
    val options: CatalogSearchOptions,
    val source: CatalogSearchSource,
    val select: (CatalogSearchSource) -> Unit,
)

@Composable
internal fun rememberCatalogSearchSession(): CatalogSearchSession {
    val app = LocalContext.current.applicationContext as ShoppingApp
    val account by app.lentaAddressSettings.current.collectAsStateWithLifecycle()
    val settings = remember(app, account.account) { app.catalogSearchSettings.forAccount(account.account) }
    val options by settings.collectAsStateWithLifecycle()
    var selected by rememberSaveable(account.account, options.defaultSource()) { mutableStateOf(options.defaultSource()) }
    return CatalogSearchSession(options, selected.takeIf { it in options.sources() } ?: options.defaultSource()) {
        selected = it
    }
}

@Composable
internal fun CatalogSearchSourceMenu(session: CatalogSearchSession, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    var expanded by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    val dismissKeyboard = rememberDismissKeyboard()
    Box(modifier) {
        TextButton(onClick = { dismissKeyboard(); expanded = true }) {
            Text("Магазин: " + session.source.label, modifier = Modifier.weight(1f, fill = false), color = p.text, fontSize = 12.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Icon(painterResource(R.drawable.ic_chevron_down), "Выбрать источник поиска",
                Modifier.size(18.dp), tint = p.textSecondary)
        }
        AppDropdownMenu(expanded, { expanded = false }) {
            session.options.sources().forEach { source ->
                AppDropdownMenuItem(text = { Text(source.label, color = p.text) },
                    onClick = { expanded = false; session.select(source) },
                    trailingIcon = if (source == session.source) { {
                        Icon(painterResource(R.drawable.ic_check), "Выбрано", Modifier.size(20.dp))
                    } } else null)
            }
            AppDropdownMenuItem(text = { Text("Настройки магазинов", color = p.text) },
                onClick = { expanded = false; settings = true })
        }
    }
    if (settings) CatalogSearchSettingsSheet { settings = false }
}

@Composable
internal fun CatalogSearchSettingsSheet(onDismiss: () -> Unit) {
    CatalogStoreSettingsEditor(onDismiss, sheet = true)
}

@Composable
internal fun CatalogStoreSettingsEditor(onDismiss: () -> Unit, sheet: Boolean = false) {
    val app = LocalContext.current.applicationContext as ShoppingApp
    val selection by app.lentaAddressSettings.current.collectAsStateWithLifecycle()
    val flow = remember(app, selection.account) { app.catalogSearchSettings.forAccount(selection.account) }
    val saved by flow.collectAsStateWithLifecycle()
    var draft by remember(selection.account, saved) { mutableStateOf(saved) }
    var lentaAddress by rememberSaveable(selection.account, selection.address) { mutableStateOf(selection.address) }
    var lentaStoreId by rememberSaveable(selection.account, selection.storeId) {
        mutableStateOf(selection.storeId)
    }
    val p = LocalPalette.current
    val parsedLentaStoreId = lentaStoreId.takeIf { it > 0L }
    val valid = !draft.lentaEnabled || (lentaAddress.isNotBlank() && parsedLentaStoreId != null)
    val dirty = draft != saved || lentaAddress.trim() != selection.address ||
        parsedLentaStoreId != selection.storeId.takeIf { it > 0L }
    val save: () -> Unit = {
        val value = draft.copy(allStores = draft.allStores && draft.lentaEnabled && draft.magnitEnabled)
        app.catalogSearchSettings.save(selection.account, value)
        if (lentaAddress.isNotBlank() && parsedLentaStoreId != null &&
            (lentaAddress.trim() != selection.address || parsedLentaStoreId != selection.storeId)) {
            app.lentaAddressSettings.saveStore(selection.account, lentaAddress, parsedLentaStoreId)
            app.cloud.signal()
        }
        onDismiss()
    }
    val fields: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.sectionGap)) {
            AppCard {
                FreshCutSectionTitle("Магазин по умолчанию")
                val providers = draft.sources().filter { it == CatalogSearchSource.LENTA || it == CatalogSearchSource.MAGNIT }
                if (providers.isEmpty()) Text("Только локальный каталог", color = p.textSecondary, style = UiTextStyles.bodySmall)
                else FreshCutSegments(providers.map { it.label }, providers.indexOf(draft.primary).coerceAtLeast(0),
                    { draft = draft.copy(primary = providers[it], allStores = false) })
                CatalogSearchSwitch("Поиск во всех магазинах", "Запрашивать подключённые каталоги одновременно",
                    draft.allStores, enabled = draft.lentaEnabled && draft.magnitEnabled) { draft = draft.copy(allStores = it) }
            }
            AppCard {
                CatalogSearchSwitch("Лента", "Поиск по названию и штрихкоду", draft.lentaEnabled) {
                    draft = draft.copy(lentaEnabled = it)
                }
                if (draft.lentaEnabled) {
                    LentaStoreSelector(lentaStoreId, lentaAddress) { store, id ->
                        lentaAddress = store.fullAddress
                        lentaStoreId = id
                    }
                }
            }
            AppCard {
                CatalogSearchSwitch("Магнит", "Поиск по названию", draft.magnitEnabled) {
                    draft = draft.copy(magnitEnabled = it)
                }
                if (draft.magnitEnabled) MagnitStoreSelector(draft.magnitStoreCode, draft.magnitStoreAddress) { store ->
                    draft = draft.copy(magnitStoreCode = store.code, magnitStoreAddress = store.address)
                }
            }
            AppCard {
                CatalogSearchSwitch("Цены других магазинов",
                    "Показывать сохранённые цены связанных товаров без дополнительных запросов",
                    draft.comparePrices) { draft = draft.copy(comparePrices = it) }
            }
        }
    }
    if (sheet) AppSheet(onDismissRequest = onDismiss, containerColor = p.sheet, hasUnsavedChanges = dirty,
        title = { SheetHeader("Настройки магазинов") }, text = fields,
        confirmButton = { SheetSaveAction(valid = dirty && valid, busy = false, onSave = save) })
    else {
        fields()
        SheetSaveAction(valid = dirty && valid, busy = false, onSave = save)
    }
}

@Composable
private fun LentaStoreSelector(selectedId: Long, selectedAddress: String, onSelect: (LentaStore, Long) -> Unit) {
    val catalog = LocalContext.current.lentaCatalog
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    val dismissKeyboard = rememberDismissKeyboard()
    var expanded by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var stores by remember { mutableStateOf<List<LentaStore>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var resolving by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableStateOf(1) }
    var hasMore by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf(0) }
    LaunchedEffect(catalog, expanded, query, page, retry) {
        if (page == 1) {
            stores = emptyList()
            hasMore = false
        }
        failure = null
        if (!expanded || query.trim().length < 2) {
            loading = false
            return@LaunchedEffect
        }
        loading = true
        try {
            if (page == 1) kotlinx.coroutines.delay(450)
            val result = catalog.searchStores(query.trim(), page)
            stores = (if (page == 1) result.stores else stores + result.stores).distinctBy { it.code }
            hasMore = result.hasMore
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failure = "Не удалось загрузить магазины Ленты."
        } finally {
            loading = false
        }
    }
    Text("Выбранный магазин", color = p.textSecondary, style = UiTextStyles.caption)
    Text(selectedAddress.ifBlank { "Магазин не выбран" }, color = p.text, style = UiTextStyles.bodyStrong)
    if (selectedId > 0L) Text("ID $selectedId", color = p.textSecondary, style = UiTextStyles.caption)
    else Text("Выберите магазин, чтобы получить его ID автоматически.", color = p.textSecondary, style = UiTextStyles.bodySmall)
    FreshCutSecondaryButton(if (expanded) "Свернуть поиск" else "Выбрать магазин", {
        if (!resolving) {
            expanded = !expanded
            page = 1
            if (expanded && query.isBlank()) query = selectedAddress.substringBefore(',').trim()
            if (!expanded) dismissKeyboard()
        }
    })
    if (expanded) {
        SheetTextField(query, { if (!resolving) { page = 1; query = it.take(200) } }, "Город или адрес")
        if (resolving) FreshCutLoading("Определение ID магазина…", compact = true)
        else {
            if (loading) FreshCutLoading("Поиск магазинов…", compact = true)
            failure?.let { message ->
                SheetFormError(message)
                FreshCutSecondaryButton("Повторить поиск", { retry++ })
            }
            if (!loading && failure == null && stores.isEmpty() && query.trim().length >= 2 && !hasMore)
                FreshCutEmptyState(R.drawable.ic_store, "Магазины не найдены", compact = true, fillAvailable = false)
            stores.forEach { store ->
                FreshCutListRow(R.drawable.ic_store, store.fullAddress, store.typeLabel,
                    selected = false, showChevron = false,
                    onClick = {
                        if (!resolving && !loading) {
                            resolving = true
                            failure = null
                            dismissKeyboard()
                            scope.launch {
                                try {
                                    val id = catalog.resolveStore(store)
                                    onSelect(store, id)
                                    expanded = false
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    failure = "Не удалось подтвердить ID магазина. Выберите магазин повторно."
                                } finally {
                                    resolving = false
                                }
                            }
                        }
                    })
            }
            if (!loading && hasMore && failure == null)
                FreshCutSecondaryButton("Показать ещё", { page++ })
        }
    }
}

@Composable
private fun MagnitStoreSelector(selectedCode: String, selectedAddress: String, onSelect: (MagnitStore) -> Unit) {
    val app = LocalContext.current.applicationContext as ShoppingApp
    val p = LocalPalette.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var stores by remember { mutableStateOf<List<MagnitStore>?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf(0) }
    val dismissKeyboard = rememberDismissKeyboard()
    LaunchedEffect(expanded, query, retry) {
        stores = null
        error = false
        loading = false
        if (!expanded || query.trim().length < 2) return@LaunchedEffect
        loading = true
        try {
            kotlinx.coroutines.delay(450)
            stores = app.magnitCatalog.searchStores(query.trim())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = true
        } finally {
            loading = false
        }
    }
    Text("Выбранный магазин", color = p.textSecondary, style = UiTextStyles.caption)
    Text(selectedAddress.ifBlank { "Магнит № $selectedCode" }, color = p.text, style = UiTextStyles.bodyStrong)
    Text("Семейный · ID $selectedCode", color = p.textSecondary, style = UiTextStyles.caption)
    FreshCutSecondaryButton(if (expanded) "Свернуть поиск" else "Выбрать магазин", {
        expanded = !expanded
        if (expanded && query.isBlank() && selectedCode == MAGNIT_STORE_CODE) query = "Йошкар-Ола"
        if (!expanded) dismissKeyboard()
    })
    if (expanded) {
        SheetTextField(query, { query = it.take(200) }, "Город или адрес")
        when {
            loading -> FreshCutLoading("Поиск магазинов…", compact = true)
            error -> {
                SheetFormError("Не удалось загрузить магазины Магнита.")
                FreshCutSecondaryButton("Повторить", { retry++ })
            }
            stores?.isEmpty() == true -> FreshCutEmptyState(R.drawable.ic_store, "Магазины не найдены",
                compact = true, fillAvailable = false)
            else -> stores.orEmpty().forEach { store ->
                FreshCutListRow(R.drawable.ic_store, store.address, "Семейный",
                    selected = selectedCode == store.code, showChevron = false,
                    onClick = {
                        onSelect(store)
                        expanded = false
                        dismissKeyboard()
                    })
            }
        }
    }
}

@Composable
private fun CatalogSearchSwitch(title: String, description: String, checked: Boolean,
    enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().heightIn(min = UiMetrics.touchTarget),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
        Column(Modifier.weight(1f)) {
            Text(title, color = p.text, fontSize = 15.sp)
            Text(description, color = p.textSecondary, fontSize = 12.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled,
            colors = SwitchDefaults.colors(checkedThumbColor = p.actionInk, checkedTrackColor = p.actionFill,
                uncheckedThumbColor = p.textSecondary, uncheckedTrackColor = p.field))
    }
}
