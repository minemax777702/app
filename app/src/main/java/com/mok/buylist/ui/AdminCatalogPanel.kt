package com.mok.buylist.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.mok.buylist.R
import com.mok.buylist.cloud.SupabaseCloud
import com.mok.buylist.data.*
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.ui.theme.UiTextStyles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun AdminCatalogPanel(cloud: SupabaseCloud) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    var directory by remember { mutableStateOf<CatalogAdminDirectory?>(null) }
    var busy by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var tab by remember { mutableIntStateOf(0) }
    var limit by remember(query, tab) { mutableIntStateOf(20) }
    var editor by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<StoreAliasEntry?>(null) }
    suspend fun reload() {
        directory = cloud.adminCatalogDirectory()
    }
    fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true; issue = null
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { issue = "Не удалось выполнить операцию. Обновите данные и повторите." }
            finally { busy = false }
        }
    }
    LaunchedEffect(cloud) {
        perform { reload() }
    }
    val data = directory
    FreshCutTabs(listOf("Продавцы", "Дубликаты"), tab, { tab = it; query = "" })
    ProductSearch(query, { query = it.take(200) }, hint = if (tab == 0) "Поиск продавцов" else "Поиск дубликатов")
    FreshCutSecondaryButton(if (busy) "Загрузка…" else "Обновить", { perform { reload() } }, enabled = !busy)
    SheetFormError(issue)
    if (data == null) {
        if (busy) FreshCutLoading("Загрузка каталога…", compact = true)
        return
    }
    val activeStores = data.stores.filterNot { it.deleted }
    if (tab == 0) {
        FreshCutCreateAction("Добавить соответствие", { editing = null; editor = true }, enabled = !busy && activeStores.isNotEmpty())
        val rows = data.aliases.filter { alias ->
            val storeName = data.stores.firstOrNull { it.id == alias.storeId }?.name.orEmpty()
            alias.key.contains(query.trim(), true) || storeName.contains(query.trim(), true)
        }
        rows.take(limit).forEach { alias ->
            val store = data.stores.firstOrNull { it.id == alias.storeId }
            val subtitle = when {
                alias.deleted -> "Отключено"
                store == null || store.deleted -> "Магазин удалён"
                else -> store.name
            }
            FreshCutListRow(R.drawable.ic_store, alias.key, subtitle, onClick = {
                if (!busy) { editing = alias; editor = true }
            })
        }
        if (rows.isEmpty()) FreshCutEmptyState(R.drawable.ic_store, "Соответствия не найдены", fillAvailable = false, compact = true)
        if (rows.size > limit) FreshCutSecondaryButton("Показать ещё", { limit += 20 })
    } else {
        val rows = data.duplicates.filter { it.names.any { name -> name.contains(query.trim(), true) } }
        rows.take(limit).forEach { candidate ->
            AppCard {
                Text(candidate.label, color = p.text, style = UiTextStyles.bodyStrong)
                Text(if (candidate.kind == "store") "Магазины" else "Товары", color = p.textSecondary, style = UiTextStyles.caption)
                candidate.names.forEach { Text(it, color = p.text, style = UiTextStyles.body) }
            }
        }
        if (rows.isEmpty()) FreshCutEmptyState(R.drawable.ic_package, "Дубликаты не найдены", fillAvailable = false, compact = true)
        if (rows.size > limit) FreshCutSecondaryButton("Показать ещё", { limit += 20 })
    }
    if (editor) {
        val row = editing
        var seller by remember(row) { mutableStateOf(row?.key.orEmpty()) }
        var storeId by remember(row) { mutableStateOf(row?.storeId.orEmpty()) }
        var disabled by remember(row) { mutableStateOf(row?.deleted ?: false) }
        var localIssue by remember(row) { mutableStateOf<String?>(null) }
        val key = receiptNameKey(seller)
        val valid = key.length in 1..200 && (disabled && row != null || activeStores.any { it.id == storeId })
        AppSheet(onDismissRequest = { editor = false }, containerColor = p.sheet, required = busy,
            hasUnsavedChanges = seller != row?.key.orEmpty() || storeId != row?.storeId.orEmpty() || disabled != (row?.deleted ?: false),
            title = { SheetHeader(if (row == null) "Новое соответствие" else "Соответствие продавца") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                    if (row == null) SheetTextField(seller, { seller = it.take(200) }, "Название продавца")
                    else Text(row.key, color = p.text, style = UiTextStyles.bodyStrong)
                    FilterSelect("Магазин", activeStores.firstOrNull { it.id == storeId }?.name ?: "Выберите магазин",
                        listOf("Выберите магазин") + activeStores.map { it.name }) { index ->
                        storeId = activeStores.getOrNull(index - 1)?.id.orEmpty()
                    }
                    if (row != null) {
                        FilterSelect("Состояние", if (disabled) "Отключено" else "Активно", listOf("Активно", "Отключено")) {
                            disabled = it == 1
                        }
                    }
                    SheetFormError(localIssue)
                }
            },
            confirmButton = {
                SheetSaveAction(valid = valid, busy = busy, onSave = {
                    perform {
                        try {
                            cloud.adminSaveStoreAlias(key, storeId, disabled, row?.updatedAt)
                            reload(); editor = false
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { localIssue = "Не удалось сохранить. Возможно, соответствие уже изменено." }
                    }
                })
            })
    }
}
