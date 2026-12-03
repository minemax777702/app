package com.mok.buylist.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mok.buylist.R
import com.mok.buylist.cloud.*
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.ui.theme.UiTextStyles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID

@Composable
internal fun ExpenseCategoryAdminPanel(cloud: SupabaseCloud) {
    val p = LocalPalette.current
    val directory by cloud.directory.collectAsStateWithLifecycle()
    val state by cloud.expenseConfig.collectAsStateWithLifecycle()
    val config = state?.forPerson(directory.me)?.takeIf { it.administrator }
    var create by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    fun reload() {
        scope.launch {
            loading = true
            try { cloud.refreshExpenseConfig() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { }
            finally { loading = false }
        }
    }
    LaunchedEffect(directory.me?.id) { reload() }
    FreshCutSecondaryButton("Создать категорию", { create = true }, enabled = config != null && !loading)
    if (config == null) {
        if (loading) FreshCutLoading("Загрузка…", compact = true)
        else FreshCutStatusCard("Категории недоступны", "Проверьте подключение.", "Повторить", { reload() })
    } else config.categories.forEach { c ->
        FreshCutListRow(R.drawable.ic_receipt, c.name,
            "Дополнительных полей: ${c.fields.size} · Пользователей: ${c.users.count { it.enabled }}",
            onClick = { detail = c.id })
    }
    detail?.let { id ->
        config?.categories?.firstOrNull { it.id == id }?.let { c ->
            AppSheet(onDismissRequest = { detail = null }, containerColor = p.sheet, title = { SheetHeader(c.name) }, text = {
                Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                    Text("Дата, сумма и пользователь", color = p.text, style = UiTextStyles.body)
                    c.fields.forEach { field ->
                        FreshCutListRow(R.drawable.ic_receipt, field.label,
                            listOf(field.unit, if (field.required) "Обязательно" else "Необязательно")
                                .filter { it.isNotBlank() }.joinToString(" · "), showChevron = false)
                    }
                    Text("Доступ к категории настраивается в профиле пользователя.", color = p.textSecondary, style = UiTextStyles.caption)
                }
            })
        }
    }
    if (create) CreateExpenseCategorySheet(cloud, { create = false })
}

@Composable
private fun CreateExpenseCategorySheet(cloud: SupabaseCloud, onDismiss: () -> Unit) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var fields by remember { mutableStateOf<List<ExpenseField>>(emptyList()) }
    var quantityKey by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val types = listOf("text", "decimal", "choice", "directory")
    val labels = listOf("Текст", "Количество", "Список значений", "Справочник")
    val valid = name.isNotBlank() && fields.all { f ->
        f.label.isNotBlank() && (f.kind != "choice" || f.options.isNotEmpty() && f.options.all { it.length <= 80 })
    }
    AppSheet(onDismissRequest = onDismiss, required = busy, containerColor = p.sheet,
        hasUnsavedChanges = name.isNotBlank() || fields.isNotEmpty(), title = { SheetHeader("Новая категория") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.sectionGap)) {
                SheetTextField(name, { name = it.take(60) }, "Название", readOnly = busy)
                Text("Дата, сумма и пользователь добавляются автоматически.", color = p.textSecondary, style = UiTextStyles.bodySmall)
                fields.forEachIndexed { index, field ->
                    key(field.key) {
                        fun update(next: ExpenseField) {
                            fields = fields.map { if (it.key == field.key) next else it }
                            if (quantityKey == field.key && (next.kind != "decimal" || !next.required)) quantityKey = null
                        }
                        AppCard {
                            Row {
                                Text("Поле ${index + 1}", Modifier.weight(1f), color = p.text, style = UiTextStyles.bodyStrong)
                                FreshCutToolbarAction(R.drawable.ic_trash, "Удалить поле", {
                                    fields = fields.filterNot { it.key == field.key }
                                    if (quantityKey == field.key) quantityKey = null
                                }, enabled = !busy)
                            }
                            SheetTextField(field.label, { update(field.copy(label = it.take(60))) }, "Название поля", readOnly = busy)
                            if (!busy) FilterSelect("Тип", labels[types.indexOf(field.kind).coerceAtLeast(0)], labels) {
                                update(field.copy(kind = types[it], unit = "", options = emptyList(), defaultValue = ""))
                            }
                            AppSwitchField("Обязательное поле", if (field.required) "Да" else "Нет", field.required,
                                { update(field.copy(required = it)) }, enabled = !busy)
                            if (field.kind == "decimal") SheetTextField(field.unit, { update(field.copy(unit = it.take(20))) }, "Единица измерения", readOnly = busy)
                            if (field.kind == "choice") {
                                var optionsText by remember { mutableStateOf(field.options.joinToString("; ")) }
                                SheetTextField(optionsText, {
                                    optionsText = it.take(2000)
                                    val options = optionsText.split(';').map { v -> v.trim() }.filter { v -> v.isNotBlank() }.distinct().take(50)
                                    update(field.copy(options = options, defaultValue = field.defaultValue.takeIf { v -> v in options }.orEmpty()))
                                }, "Варианты через точку с запятой", readOnly = busy)
                                if (field.options.isNotEmpty() && !busy) {
                                    val options = listOf("") + field.options
                                    FilterSelect("По умолчанию", field.defaultValue.ifBlank { "Не задано" }, options.map { it.ifBlank { "Не задано" } }) {
                                        update(field.copy(defaultValue = options[it]))
                                    }
                                }
                            }
                        }
                    }
                }
                FreshCutSecondaryButton("Добавить поле", {
                    fields = fields + ExpenseField("f_" + UUID.randomUUID().toString().replace("-", ""), "", "text", true)
                }, enabled = !busy && fields.size < 12)
                val quantities = fields.filter { it.kind == "decimal" && it.required }
                if (quantities.isNotEmpty() && !busy) {
                    val ids = listOf<String?>(null) + quantities.map { it.key }
                    val values = listOf("Не рассчитывать") + quantities.map { it.label.ifBlank { "Количество" } }
                    FilterSelect("Расчёт цены за единицу", values[ids.indexOf(quantityKey).coerceAtLeast(0)], values) { quantityKey = ids[it] }
                }
                Text("После создания структура полей фиксируется, чтобы сохранить историю.", color = p.textSecondary, style = UiTextStyles.caption)
                SheetFormError(error)
            }
        }, confirmButton = {
            SheetSaveAction(valid = valid, busy = busy, onSave = {
                busy = true; error = null
                scope.launch {
                    try { cloud.createExpenseCategory(name.trim(), fields, quantityKey); onDismiss() }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = "Не удалось создать категорию. Проверьте подключение и заполнение полей." }
                    finally { busy = false }
                }
            })
        })
}
