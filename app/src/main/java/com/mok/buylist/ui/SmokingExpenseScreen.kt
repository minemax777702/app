package com.mok.buylist.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mok.buylist.R
import com.mok.buylist.cloud.*
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.ui.theme.UiTextStyles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.UUID

private val smokingDateFormat = DateTimeFormatter.ofPattern("dd.MM.uuuu").withResolverStyle(ResolverStyle.STRICT)

internal fun parseSmokingDate(value: String, today: LocalDate): LocalDate? =
    runCatching { LocalDate.parse(value.trim(), smokingDateFormat) }.getOrNull()
        ?.takeIf { !it.isBefore(LocalDate.of(1900, 1, 1)) && !it.isAfter(today) }

internal fun parseSmokingAmount(value: String): Long? {
    val normalized = value.trim().replace(',', '.')
    if (!normalized.matches(Regex("""\d{1,7}(?:\.\d{1,2})?"""))) return null
    return runCatching { normalized.toBigDecimal().movePointRight(2).longValueExact() }.getOrNull()
        ?.takeIf { it in 1L..100_000_000L }
}

private fun smokingUserLabel(directory: CloudDirectory, id: String): String {
    val name = directory.people.firstOrNull { it.id == id }?.name ?: "Пользователь"
    return if (id == directory.me?.id) "$name (Вы)" else name
}

@Composable
internal fun SmokingExpenseSheet(cloud: SupabaseCloud, access: SmokingAccess, directory: CloudDirectory,
    onDismiss: () -> Unit, onSaved: () -> Unit, original: SmokingExpense? = null) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    val choices = access.users.filter { ((it.enabled && it.active) || it.userId == original?.userId) &&
        (access.administrator || it.userId == access.account) }
        .map { it.userId }.sortedWith(compareByDescending<String> { it == access.account }.thenBy { smokingUserLabel(directory, it) })
    if (choices.isEmpty()) return
    var target by rememberSaveable(access.account, original?.id) { mutableStateOf(original?.userId ?: choices.first()) }
    var date by rememberSaveable(access.account, original?.id) { mutableStateOf((original?.date ?: LocalDate.now()).format(smokingDateFormat)) }
    var amount by rememberSaveable(access.account, original?.id) {
        mutableStateOf(original?.amountKopecks?.let { java.math.BigDecimal.valueOf(it, 2).toPlainString().replace('.', ',') }.orEmpty())
    }
    var entryId by rememberSaveable(access.account) { mutableStateOf(UUID.randomUUID().toString()) }
    var busy by remember { mutableStateOf(false) }
    var attempted by rememberSaveable { mutableStateOf(false) }
    var issue by remember { mutableStateOf<String?>(null) }
    val today = LocalDate.now()
    val day = parseSmokingDate(date, today)
    val kopecks = parseSmokingAmount(amount)
    val selected = target.takeIf { it in choices }
    AppSheet(onDismissRequest = onDismiss, containerColor = p.sheet, required = busy,
        hasUnsavedChanges = if (original == null) amount.isNotBlank() else
            target != original.userId || day != original.date || kopecks != original.amountKopecks,
        title = { SheetHeader(if (original == null) "Расходы на курение" else "Редактировать расход") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.sectionGap)) {
                SheetTextField(date, { date = it.take(10); issue = null }, "Дата (ДД.ММ.ГГГГ)",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text), readOnly = busy || attempted)
                SheetTextField(amount, { amount = it.take(10); issue = null }, "Сумма, ₽",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), readOnly = busy || attempted)
                val label = selected?.let { smokingUserLabel(directory, it) } ?: "Выберите пользователя"
                if (access.administrator && !attempted && !busy) {
                    FilterSelect("Пользователь", label, choices.map { smokingUserLabel(directory, it) }) { target = choices[it] }
                } else SheetTextField(label, {}, "Пользователь", readOnly = true)
                if (date.isNotBlank() && day == null) SheetFormError("Укажите корректную дату не позднее сегодняшней.")
                if (amount.isNotBlank() && kopecks == null) SheetFormError("Укажите положительную сумму с точностью до копеек.")
                if (selected == null) SheetFormError("У пользователя отключён учёт расходов.")
                SheetFormError(issue)
            }
        },
        confirmButton = {
            SheetSaveAction(valid = day != null && kopecks != null && selected != null, busy = busy,
                label = if (attempted) "Повторить сохранение" else "Сохранить",
                onSave = {
                    val validDay = day ?: return@SheetSaveAction
                    val validAmount = kopecks ?: return@SheetSaveAction
                    val validUser = selected ?: return@SheetSaveAction
                    if (busy) return@SheetSaveAction
                    busy = true; attempted = true; issue = null
                    scope.launch {
                        try {
                            if (original == null) cloud.addSmokingExpense(entryId, validUser, validDay, validAmount)
                            else cloud.updateSmokingExpense(original, validUser, validDay, validAmount)
                            onSaved()
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) {
                            issue = if (original == null)
                                "Не удалось подтвердить сохранение. Проверьте подключение и повторите. Повтор не создаст дубликат."
                            else "Не удалось изменить расход. Проверьте подключение или закройте окно и обновите статистику."
                        } finally { busy = false }
                    }
                })
        })
}

@Composable
internal fun SmokingExpenseStats(cloud: SupabaseCloud, access: SmokingAccess, directory: CloudDirectory,
    period: ExpensePeriod, onPeriodChange: (ExpensePeriod) -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val people = access.users.filter { (it.enabled || it.hasHistory) && (access.administrator || it.userId == access.account) }
        .map { it.userId }.sortedBy { smokingUserLabel(directory, it) }
    var target by rememberSaveable(access.account, access.administrator) { mutableStateOf<String?>(null) }
    val actualTarget = target?.takeIf { it in people } ?: if (access.administrator) null else access.account
    val today = LocalDate.now()
    val from = periodStart(period, today)
    key(access.account, access.administrator, actualTarget, period, today) {
        val scope = rememberCoroutineScope()
        var editing by remember { mutableStateOf<SmokingExpense?>(null) }
        var deleting by remember { mutableStateOf<SmokingExpense?>(null) }
        var deletingBusy by remember { mutableStateOf(false) }
        var deleteIssue by remember { mutableStateOf<String?>(null) }
        var page by remember { mutableStateOf<SmokingExpensePage?>(null) }
        var entries by remember { mutableStateOf<List<SmokingExpense>>(emptyList()) }
        var loading by remember { mutableStateOf(false) }
        var issue by remember { mutableStateOf<String?>(null) }
        var request by remember { mutableStateOf(0) }
        suspend fun load(before: SmokingExpense?) {
            loading = true; issue = null
            try {
                val response = cloud.readSmokingExpenses(from, today, actualTarget, before)
                entries = if (before == null) response.entries else (entries + response.entries).distinctBy { it.id }
                page = response
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { issue = "Не удалось загрузить расходы. Проверьте подключение." }
            finally { loading = false }
        }
        LaunchedEffect(request) { load(null) }
        LazyColumn(modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = UiMetrics.screenInset, vertical = UiMetrics.sectionGap),
            verticalArrangement = Arrangement.spacedBy(UiMetrics.sectionGap)) {
            item {
                FilterSelect("Период", period.title, ExpensePeriod.entries.map { it.title }) { onPeriodChange(ExpensePeriod.entries[it]) }
                if (access.administrator) {
                    Spacer(Modifier.height(UiMetrics.gap))
                    val ids = listOf<String?>(null) + people
                    val labels = listOf("Все пользователи") + people.map { smokingUserLabel(directory, it) }
                    FilterSelect("Пользователь", labels[ids.indexOf(actualTarget).coerceAtLeast(0)], labels) { target = ids[it] }
                }
            }
            item {
                AppCard {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Расходы на курение", Modifier.weight(1f), color = p.textSecondary, style = UiTextStyles.bodySmall)
                        FreshCutToolbarAction(R.drawable.ic_sync, "Обновить расходы", { request++ }, enabled = !loading)
                    }
                    page?.let {
                        Text(formatUiMoney(it.totalKopecks), color = p.text, style = UiTextStyles.panelTitle)
                        Text("Записей: ${it.count}", color = p.textSecondary, style = UiTextStyles.bodySmall)
                    }
                    Text("Не входят в расходы на товары.", color = p.textSecondary, style = UiTextStyles.caption)
                }
            }
            if (loading && page == null) item { FreshCutLoading("Загрузка расходов…", compact = true) }
            issue?.let { message -> item {
                SheetFormError(message)
                FreshCutSecondaryButton("Повторить", { request++ }, enabled = !loading)
            } }
            if (!loading && page?.count == 0L && issue == null) item {
                FreshCutEmptyState(R.drawable.ic_receipt, "Расходов пока нет", fillAvailable = false, compact = true)
            }
            items(entries, key = { it.id }) { row ->
                var menu by remember(row.id) { mutableStateOf(false) }
                FreshCutListRow(R.drawable.ic_receipt, row.date.format(smokingDateFormat),
                    smokingUserLabel(directory, row.userId), value = formatUiMoney(row.amountKopecks), showChevron = false,
                    onClick = { if (!loading) editing = row },
                    trailing = {
                        Box {
                            FreshCutToolbarAction(R.drawable.ic_more, "Действия с расходом", { menu = true },
                                enabled = !loading, quiet = true, tint = p.textSecondary, iconSize = 20.dp)
                            AppDropdownMenu(menu, { menu = false }) {
                                AppDropdownMenuItem(text = { Text("Редактировать") }, onClick = { menu = false; editing = row })
                                AppDropdownMenuItem(text = { Text("Удалить") }, onClick = {
                                    menu = false; deleteIssue = null; deleting = row
                                })
                            }
                        }
                    })
            }
            if (page?.hasMore == true) item {
                FreshCutSecondaryButton(if (loading) "Загрузка…" else "Показать ещё", {
                    if (!loading) { val before = entries.lastOrNull(); if (before != null) scope.launch { load(before) } }
                }, enabled = !loading)
            }
        }
        editing?.let { row ->
            SmokingExpenseSheet(cloud, access, directory, onDismiss = { editing = null; request++ },
                onSaved = { editing = null; request++ }, original = row)
        }
        deleting?.let { row ->
            AppSheet(onDismissRequest = { if (!deletingBusy) { deleting = null; request++ } },
                required = deletingBusy, containerColor = p.sheet, title = { SheetHeader("Удалить расход?") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                        Text("${row.date.format(smokingDateFormat)} · ${formatUiMoney(row.amountKopecks)}", color = p.text)
                        SheetFormError(deleteIssue)
                    }
                }, confirmButton = {
                    SheetActionButton(destructive = true, enabled = !deletingBusy, onClick = {
                        deletingBusy = true; deleteIssue = null
                        scope.launch {
                            try {
                                cloud.deleteSmokingExpense(row)
                                deleting = null; request++
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { deleteIssue = "Не удалось удалить расход. Обновите статистику или повторите." }
                            finally { deletingBusy = false }
                        }
                    }) { Text("Удалить") }
                })
        }
    }
}
