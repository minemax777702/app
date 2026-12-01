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
    var merge by remember { mutableStateOf<CatalogDuplicateCandidate?>(null) }
    var productMerge by remember { mutableStateOf<CatalogDuplicateCandidate?>(null) }
    var projection by remember { mutableStateOf<com.mok.buylist.cloud.CatalogProjectionStatus?>(null) }
    var cutover by remember { mutableStateOf<com.mok.buylist.cloud.CatalogCutoverReport?>(null) }
    suspend fun reload() {
        directory = cloud.adminCatalogDirectory()
        projection = try { cloud.adminCatalogProjectionStatus() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
        cutover = try { cloud.adminCatalogCutoverReport() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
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
    FreshCutTabs(listOf("Продавцы", "Дубликаты", "Структура"), tab, { tab = it; query = "" })
    if (tab != 2) ProductSearch(query, { query = it.take(200) }, hint = if (tab == 0) "Поиск продавцов" else "Поиск дубликатов")
    FreshCutSecondaryButton(if (busy) "Загрузка…" else "Обновить", { perform { reload() } }, enabled = !busy)
    SheetFormError(issue)
    if (data == null) {
        if (busy) FreshCutLoading("Загрузка каталога…", compact = true)
        return
    }
    if (tab == 2) {
        val status = projection
        AppCard {
            Text("Нормализованный каталог", color = p.text, style = UiTextStyles.bodyStrong)
            if (status == null) {
                Text("Состояние структуры недоступно", color = p.textSecondary, style = UiTextStyles.bodySmall)
            } else {
                Text(if (status.current) "Ревизия перенесена" else "Требуется повторный перенос",
                    color = if (status.current) p.text else p.error, style = UiTextStyles.bodySmall)
                FreshCutDetailLine("Исходная ревизия", status.revision.toString())
                FreshCutDetailLine("Перенесённая ревизия", status.importedRevision?.toString() ?: "—")
                FreshCutDetailLine("Активные товары", status.products.toString())
                FreshCutDetailLine("Активные магазины", status.stores.toString())
                FreshCutDetailLine("Уникальные GTIN", status.gtins.toString())
                FreshCutDetailLine("Активные связи", status.links.toString())
                FreshCutDetailLine("Цены", status.prices.toString())
                FreshCutDetailLine("Записи для проверки", status.issues.toString())
            }
            val readiness = cutover
            Text(when {
                readiness == null -> "Проверка перехода недоступна"
                readiness.verified -> "Чтение из таблиц проверено. Совместимый снимок сохранён."
                !readiness.metadataCurrent -> "Требуется подготовка структуры"
                readiness.issues.isNotEmpty() -> "Переход заблокирован проблемными записями"
                else -> "Требуется проверка совпадения данных"
            }, color = if (readiness?.verified == true) p.text else p.textSecondary, style = UiTextStyles.bodySmall)
            readiness?.issues?.forEach { problem ->
                Text(when (problem.type) {
                    "invalid_barcode_claim" -> "Некорректный штрихкод"
                    "orphan_store_product" -> "Связь без товара или магазина"
                    "ambiguous_gtin" -> "Неоднозначный штрихкод"
                    else -> "Запись требует проверки"
                }, color = p.error, style = UiTextStyles.bodySmall)
                Text(problem.key, color = p.textSecondary, style = UiTextStyles.caption)
            }
            FreshCutSecondaryButton("Перенести актуальный каталог", {
                perform { cloud.adminRefreshCatalogProjection(); reload() }
            }, enabled = !busy)
        }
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
                if (candidate.kind == "store") FreshCutSecondaryButton("Объединить магазины", { merge = candidate }, enabled = !busy)
                else FreshCutSecondaryButton("Объединить товары", { productMerge = candidate }, enabled = !busy)
            }
        }
        if (rows.isEmpty()) FreshCutEmptyState(R.drawable.ic_package, "Дубликаты не найдены", fillAvailable = false, compact = true)
        if (rows.size > limit) FreshCutSecondaryButton("Показать ещё", { limit += 20 })
    }
    merge?.let { candidate ->
        val choices = activeStores.filter { it.id in candidate.keys && it.id != lentaStoreId() }
        var source by remember(candidate) { mutableStateOf(choices.firstOrNull()?.id.orEmpty()) }
        var target by remember(candidate) { mutableStateOf(choices.getOrNull(1)?.id.orEmpty()) }
        var preview by remember(source, target) { mutableStateOf<StoreMergePlan?>(null) }
        val valid = source.isNotBlank() && target.isNotBlank() && source != target
        AppSheet(onDismissRequest = { merge = null }, containerColor = p.sheet, required = busy,
            title = { SheetHeader("Объединить магазины") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                    FilterSelect("Перенести из", choices.firstOrNull { it.id == source }?.name.orEmpty(), choices.map { it.name }) {
                        source = choices[it].id
                    }
                    FilterSelect("Перенести в", choices.firstOrNull { it.id == target }?.name.orEmpty(), choices.map { it.name }) {
                        target = choices[it].id
                    }
                    Text("Товары и цены будут перенесены. Исходный магазин будет скрыт; история покупок сохранится.", color = p.textSecondary, style = UiTextStyles.bodySmall)
                    preview?.let { plan ->
                        Text("Связей для переноса: ${plan.movedProducts}", color = p.text)
                        if (plan.conflictNames.isNotEmpty()) {
                            Text("Разные цены. Сначала устраните конфликт:", color = p.error)
                            plan.conflictNames.forEach { Text(it, color = p.text) }
                        }
                    }
                    SheetFormError(issue)
                }
            },
            confirmButton = {
                val checked = preview
                SheetSaveAction(valid = valid && (checked == null || checked.conflictNames.isEmpty()), busy = busy,
                    label = if (checked == null) "Проверить" else "Объединить", onSave = {
                        val from = source; val to = target
                        perform {
                            val plan = cloud.adminMergeStores(from, to, checked == null)
                            preview = plan
                            if (checked != null && plan.conflictNames.isEmpty()) { reload(); merge = null }
                        }
                    })
            })
    }
    productMerge?.let { candidate ->
        val choices = candidate.keys.zip(candidate.names)
        // Show a short identifier even when names are identical.
        val labels = choices.map { (key, name) -> "$name · ${key.takeLast(8)}" }
        var source by remember(candidate) { mutableStateOf(choices.first().first) }
        var target by remember(candidate) { mutableStateOf(choices[1].first) }
        var preview by remember(source, target) { mutableStateOf<ProductMergePlan?>(null) }
        AppSheet(onDismissRequest = { productMerge = null }, containerColor = p.sheet, required = busy,
            title = { SheetHeader("Объединить товары") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                    FilterSelect("Перенести из", labels[choices.indexOfFirst { it.first == source }], labels) { source = choices[it].first }
                    FilterSelect("Основной товар", labels[choices.indexOfFirst { it.first == target }], labels) { target = choices[it].first }
                    Text("Подтвердите, что это один товар и одна фасовка. Архивные покупки не будут изменены.", color = p.textSecondary, style = UiTextStyles.bodySmall)
                    preview?.let { plan ->
                        Text("Связей магазинов: ${plan.movedProducts} · Штрихкодов: ${plan.movedBarcodes}", color = p.text)
                        plan.conflictNames.forEach { Text(it, color = p.error) }
                    }
                    SheetFormError(issue)
                }
            },
            confirmButton = {
                val checked = preview
                SheetSaveAction(valid = source != target && (checked == null || checked.conflictNames.isEmpty()), busy = busy,
                    label = if (checked == null) "Проверить" else "Объединить", onSave = {
                        val from = source; val to = target
                        perform {
                            val plan = cloud.adminMergeProducts(from, to, checked == null)
                            preview = plan
                            if (checked != null && plan.conflictNames.isEmpty()) { reload(); productMerge = null }
                        }
                    })
            })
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
