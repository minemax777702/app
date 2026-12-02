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
import com.mok.buylist.data.*
import com.mok.buylist.ui.theme.LocalPalette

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
internal fun CatalogSearchSourceMenu(session: CatalogSearchSession) {
    val p = LocalPalette.current
    var expanded by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    val dismissKeyboard = rememberDismissKeyboard()
    Box {
        TextButton(onClick = { dismissKeyboard(); expanded = true }) {
            Text("Магазин: " + session.source.label, color = p.text, fontSize = 12.sp)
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
            AppDropdownMenuItem(text = { Text("Настройки поиска", color = p.text) },
                onClick = { expanded = false; settings = true })
        }
    }
    if (settings) CatalogSearchSettingsSheet { settings = false }
}

@Composable
internal fun CatalogSearchSettingsSheet(onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext as ShoppingApp
    val selection by app.lentaAddressSettings.current.collectAsStateWithLifecycle()
    val flow = remember(app, selection.account) { app.catalogSearchSettings.forAccount(selection.account) }
    val saved by flow.collectAsStateWithLifecycle()
    var draft by remember(selection.account, saved) { mutableStateOf(saved) }
    val p = LocalPalette.current
    AppSheet(onDismissRequest = onDismiss, containerColor = p.sheet,
        hasUnsavedChanges = draft != saved,
        title = { SheetHeader("Поиск товаров") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                Text("Магазин по умолчанию", color = p.text, fontSize = 14.sp)
                val providers = draft.sources().filter { it != CatalogSearchSource.ALL && it != CatalogSearchSource.LOCAL }
                if (providers.isEmpty()) Text("Только локальный каталог", color = p.textSecondary, fontSize = 13.sp)
                else FreshCutSegments(providers.map { it.label }, providers.indexOf(draft.primary).coerceAtLeast(0),
                    { draft = draft.copy(primary = providers[it], allStores = false) })
                CatalogSearchSwitch("Лента", "Поиск по названию и штрихкоду", draft.lentaEnabled) {
                    draft = draft.copy(lentaEnabled = it)
                }
                CatalogSearchSwitch("Магнит", "Магазин № $MAGNIT_STORE_CODE · поиск по названию", draft.magnitEnabled) {
                    draft = draft.copy(magnitEnabled = it)
                }
                CatalogSearchSwitch("Перекрёсток", "Экспериментальный каталог · магазин $PEREKRESTOK_STORE_CODE", draft.perekrestokEnabled) {
                    draft = draft.copy(perekrestokEnabled = it)
                }
                CatalogSearchSwitch("Поиск во всех магазинах", "Запрашивать подключённые каталоги одновременно",
                    draft.allStores, enabled = CatalogSearchSource.ALL in draft.sources()) { draft = draft.copy(allStores = it) }
                CatalogSearchSwitch("Сравнение цен", "Только подтверждённые связи и сохранённые цены, без дополнительных запросов",
                    draft.comparePrices) { draft = draft.copy(comparePrices = it) }
            }
        },
        confirmButton = { SheetSaveAction(valid = draft != saved, busy = false, onSave = {
            val value = draft.copy(allStores = draft.allStores && (CatalogSearchSource.ALL in draft.sources()))
            app.catalogSearchSettings.save(selection.account, value)
            onDismiss()
        }) })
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
