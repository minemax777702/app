package com.mok.buylist.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mok.buylist.R
import com.mok.buylist.cloud.*
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.ui.theme.UiTextStyles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

private val ledgerDate = DateTimeFormatter.ofPattern("dd.MM.uuuu")
private fun moneyInput(amount: Long) = BigDecimal.valueOf(amount, 2).toPlainString().replace('.', ',')
private fun quantityInput(amount: BigDecimal) = amount.stripTrailingZeros().toPlainString().replace('.', ',')
private fun userLabel(directory: CloudDirectory, id: String): String {
    val name = directory.people.firstOrNull { it.id == id }?.name ?: "Пользователь"
    return if (id == directory.me?.id) "$name (Вы)" else name
}

@Composable
internal fun ExpenseLedgerScreen(cloud: SupabaseCloud) {
    val p = LocalPalette.current
    val directory by cloud.directory.collectAsStateWithLifecycle()
    val signedIn by cloud.signedIn.collectAsStateWithLifecycle()
    val state by cloud.expenseConfig.collectAsStateWithLifecycle()
    val syncState by cloud.expenseSyncState.collectAsStateWithLifecycle()
    val config = state?.forPerson(directory.me)?.takeIf { signedIn }
    var selectedId by rememberSaveable { mutableStateOf("") }
    val categories = config?.visibleCategories.orEmpty()
    val category = categories.firstOrNull { it.id == selectedId } ?: categories.firstOrNull()
    var refresh by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(directory.me?.id, signedIn, refresh) {
        if (signedIn && directory.me != null) {
            busy = true
            try { cloud.refreshExpenseConfig() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { }
            finally { busy = false }
        }
    }
    var adding by remember(config?.account, category?.id) { mutableStateOf(false) }
    var discardBlocked by remember(config?.account) { mutableStateOf(false) }
    var backupOpen by remember(config?.account) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().background(p.background)) {
        FreshCutRootHeader("ВАШИ ДАННЫЕ", "Расходы", "") {
            if (config != null && category != null && category.writableUsers(config.account, config.administrator).isNotEmpty())
                FreshCutToolbarAction(R.drawable.ic_plus, "Добавить расход", { adding = true })
        }
        if (config != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = UiMetrics.screenInset), horizontalArrangement = Arrangement.End) {
                FreshCutSecondaryButton("Резервная копия расходов", { backupOpen = true })
            }
        }
        syncState?.takeIf { signedIn && config?.account == it.account && (it.pending > 0 || it.blocked > 0) }?.let { status ->
            Column(Modifier.fillMaxWidth().padding(horizontal = UiMetrics.screenInset, vertical = UiMetrics.gap),
                verticalArrangement = Arrangement.spacedBy(UiMetrics.tightGap)) {
                if (status.pending > 0) Text("Ожидают синхронизации: ${status.pending}", color = p.textSecondary, style = UiTextStyles.caption)
                if (status.blocked > 0) {
                    Text("Требуют проверки: ${status.blocked}. Сервер не принял изменения.", color = p.error, style = UiTextStyles.caption)
                    FreshCutSecondaryButton("Отменить отклонённые изменения", { discardBlocked = true })
                }
            }
        }
        when {
            !signedIn -> FreshCutEmptyState(R.drawable.ic_receipt, "Войдите в аккаунт", Modifier.weight(1f))
            config == null -> {
                if (busy) FreshCutLoading("Загрузка расходов…")
                else Column(Modifier.fillMaxWidth().padding(UiMetrics.screenInset)) {
                    FreshCutStatusCard("Расходы недоступны", "Проверьте подключение.", "Повторить", { refresh++ })
                }
            }
            category == null -> FreshCutEmptyState(R.drawable.ic_receipt, "Нет доступных категорий", Modifier.weight(1f),
                description = "Администратор может включить учёт расходов в вашем профиле.")
            else -> {
                FreshCutTabs(categories.map { it.name }, categories.indexOf(category), { selectedId = categories[it].id },
                    Modifier.padding(horizontal = UiMetrics.screenInset), scrollable = true)
                key(config.account, config.administrator, category.id) {
                    ExpenseJournal(cloud, config, category, directory, Modifier.weight(1f), adding, { adding = it })
                }
            }
        }
    }
    if (backupOpen && config != null) key(config.account) {
        ExpenseBackupSheet(cloud, config.account, { backupOpen = false }) { refresh++ }
    }
    if (discardBlocked) AppSheet(onDismissRequest = { discardBlocked = false }, containerColor = p.sheet,
        title = { SheetHeader("Отменить локальные изменения?") },
        text = { Text("Будут отменены только отклонённые изменения. Серверные расходы не изменятся.", color = p.textSecondary) },
        confirmButton = { SheetActionButton(destructive = true, onClick = {
            discardBlocked = false
            scope.launch {
                try { cloud.discardBlockedExpenseChanges(); refresh++ }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { refresh++ }
            }
        }) { Text("Отменить изменения") } },
        dismissButton = { SheetActionButton(onClick = { discardBlocked = false }) { Text("Назад") } })
}

@Composable
private fun ExpenseBackupSheet(cloud: SupabaseCloud, account: String, onDismiss: () -> Unit, onRestored: () -> Unit) {
    val context = LocalContext.current
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null && !busy) {
            busy = true
            message = null
            scope.launch {
                try {
                    val bytes = cloud.exportExpenseBackup(account)
                    withContext(Dispatchers.IO) {
                        requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                    }
                    message = "Копия собственных расходов сохранена"
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { message = "Не удалось создать полную копию. Проверьте подключение и доступ к файлу." }
                finally { busy = false }
            }
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !busy) {
            busy = true
            message = null
            scope.launch {
                try {
                    val bytes = withContext(Dispatchers.IO) {
                        requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                            val output = java.io.ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                require(output.size() + count <= MAX_EXPENSE_BACKUP_BYTES)
                                output.write(buffer, 0, count)
                            }
                            output.toByteArray()
                        }
                    }
                    val result = cloud.importExpenseBackup(account, bytes)
                    message = "Восстановлено категорий: ${result.restoredCategories}, изменений: ${result.restoredMutations}. Конфликтов: ${result.conflicts}."
                    onRestored()
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { message = "Не удалось прочитать копию. Нужен неповреждённый файл этого аккаунта." }
                finally { busy = false }
            }
        }
    }
    AppSheet(onDismissRequest = { if (!busy) onDismiss() }, required = busy, containerColor = p.sheet,
        title = { SheetHeader("Резервная копия расходов") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                Text("Файл содержит собственный журнал и несинхронизированные изменения. Храните его в безопасном месте.",
                    color = p.textSecondary, style = UiTextStyles.bodySmall)
                Text("При восстановлении подтверждённые записи не отправляются повторно на сервер. Текущие данные имеют приоритет.",
                    color = p.textSecondary, style = UiTextStyles.bodySmall)
                FreshCutSecondaryButton("Сохранить копию", {
                    create.launch("buylist-expenses-${LocalDate.now()}.json")
                }, enabled = !busy)
                FreshCutSecondaryButton("Восстановить из файла", {
                    open.launch(arrayOf("application/json", "application/octet-stream"))
                }, enabled = !busy)
                if (busy) FreshCutLoading("Обработка копии…", compact = true)
                message?.let { Text(it, color = p.text, style = UiTextStyles.bodySmall) }
            }
        },
        confirmButton = { SheetActionButton(enabled = !busy, onClick = onDismiss) { Text("Закрыть") } })
}

@Composable
private fun ExpenseJournal(cloud: SupabaseCloud, config: ExpenseConfig, category: ExpenseCategory,
    directory: CloudDirectory, modifier: Modifier, adding: Boolean, setAdding: (Boolean) -> Unit) {
    val p = LocalPalette.current
    var period by rememberSaveable { mutableStateOf(ExpensePeriod.MONTH) }
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    var filters by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var filterOpen by remember { mutableStateOf(false) }
    var directoryField by remember { mutableStateOf<ExpenseField?>(null) }
    val today = LocalDate.now()
    val canAdd = category.writableUsers(config.account, config.administrator).isNotEmpty()
    val people = category.users.filter { it.enabled || it.hasHistory }.map { it.userId }
    val actualTarget = if (!config.administrator) config.account else target?.takeIf { it in people }
    val filterFields = category.fields.filter { it.kind == "choice" || it.kind == "directory" }
    if (filterOpen) {
        var draftPeriod by remember { mutableStateOf(period) }
        var draftTarget by remember { mutableStateOf(actualTarget) }
        var draftFilters by remember { mutableStateOf(filters) }
        FreshCutFilterSheet("Фильтры расходов", onDismiss = { filterOpen = false },
            onReset = { draftPeriod = ExpensePeriod.MONTH; draftTarget = null; draftFilters = emptyMap() },
            onApply = { period = draftPeriod; target = draftTarget; filters = draftFilters; filterOpen = false }) {
            FilterSelect("Период", draftPeriod.title, ExpensePeriod.entries.map { it.title }) { draftPeriod = ExpensePeriod.entries[it] }
            if (config.administrator) {
                val ids = listOf<String?>(null) + people
                val labels = listOf("Все пользователи") + people.map { userLabel(directory, it) }
                FilterSelect("Пользователь", labels[ids.indexOf(draftTarget).coerceAtLeast(0)], labels) { draftTarget = ids[it] }
            }
            filterFields.forEach { field ->
                val options = listOf("" to "Все") + if (field.kind == "choice") field.options.map { it to it }
                    else category.directory.filter { it.key == field.key }.map { it.id to it.label }
                FilterSelect(field.label, options.firstOrNull { it.first == draftFilters[field.key].orEmpty() }?.second ?: "Все",
                    options.map { it.second }) { index ->
                    val value = options[index].first
                    draftFilters = if (value.isBlank()) draftFilters - field.key else draftFilters + (field.key to value)
                }
            }
        }
    }
    key(actualTarget, filters, period, today) {
        val scope = rememberCoroutineScope()
        var page by remember { mutableStateOf<LedgerPage?>(null) }
        var entries by remember { mutableStateOf<List<LedgerExpense>>(emptyList()) }
        var loading by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        var request by remember { mutableStateOf(0) }
        var editing by remember { mutableStateOf<LedgerExpense?>(null) }
        var deleting by remember { mutableStateOf<LedgerExpense?>(null) }
        var deletingBusy by remember { mutableStateOf(false) }
        var deleteError by remember { mutableStateOf<String?>(null) }
        suspend fun load(before: LedgerExpense? = null) {
            loading = true; error = null
            try {
                val result = cloud.readExpenses(category.id, periodStart(period, today), today, actualTarget, filters, before)
                entries = if (before == null) result.entries else (entries + result.entries).distinctBy { it.id }
                page = result
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "Не удалось загрузить расходы. Проверьте подключение." }
            finally { loading = false }
        }
        LaunchedEffect(request) { load() }
        Row(Modifier.fillMaxWidth().padding(horizontal = UiMetrics.screenInset, vertical = UiMetrics.gap),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(UiMetrics.tightGap)) {
                Text(period.title, color = p.text, style = UiTextStyles.bodyStrong)
                val selectedFilters = filterFields.mapNotNull { field ->
                    filters[field.key]?.let { category.display(field, it) }
                } + listOfNotNull(actualTarget?.takeIf { config.administrator }?.let { userLabel(directory, it) })
                if (selectedFilters.isNotEmpty()) Text(selectedFilters.joinToString(", "),
                    color = p.textSecondary, style = UiTextStyles.caption, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            FreshCutFilterAction(onClick = { filterOpen = true })
        }
        LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = UiMetrics.screenInset, vertical = UiMetrics.gap),
            verticalArrangement = Arrangement.spacedBy(UiMetrics.sectionGap)) {
            category.fields.filter { it.kind == "directory" }.forEach { field ->
                item(key = "directory:${field.key}") {
                    FreshCutListRow(R.drawable.ic_store,
                        if (category.id == "fuel" && field.key == "station") "Заправки" else field.label,
                        "В справочнике: ${category.directory.count { it.key == field.key && it.active }}",
                        onClick = { directoryField = field })
                }
            }
            item(key = "summary") {
                AppCard(gap = UiMetrics.tightGap) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(UiMetrics.tightGap)) {
                            Text("Расходы за период", color = p.textSecondary, style = UiTextStyles.bodySmall)
                            page?.let { result ->
                                Text(formatUiMoney(result.amount), color = p.text, style = UiTextStyles.summaryValue)
                                Text("Записей: ${result.count}", color = p.textSecondary, style = UiTextStyles.caption)
                                if (result.offline) Text("Офлайн · сохранённые данные", color = p.textSecondary, style = UiTextStyles.caption)
                            }
                        }
                        FreshCutToolbarAction(R.drawable.ic_sync, "Обновить расходы", { request++ }, enabled = !loading, quiet = true)
                    }
                    page?.takeIf { it.count > 0 }?.let { result ->
                        category.quantity?.let { field ->
                            val unit = field.unit.ifBlank { "ед." }
                            val volume = result.quantity
                            val average = result.averagePrice
                            if (volume != null || average != null) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                                    if (volume != null) Column(Modifier.weight(1f)) {
                                        Text(if (category.id == "fuel") "Заправлено" else "Количество",
                                            color = p.textSecondary, style = UiTextStyles.caption)
                                        Text("${quantityInput(volume)} $unit", color = p.text, style = UiTextStyles.bodyStrong)
                                    }
                                    if (average != null) Column(Modifier.weight(1f)) {
                                        Text("Средняя цена", color = p.textSecondary, style = UiTextStyles.caption)
                                        Text("${formatUiMoney(average)}/$unit", color = p.text, style = UiTextStyles.bodyStrong)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (category.quantity != null && page?.series.orEmpty().size > 1) item(key = "price-trend") {
                val zone = ZoneId.systemDefault()
                val series = page?.series.orEmpty().map { point ->
                    ProductPricePoint(point.date.atStartOfDay(zone).toInstant().toEpochMilli(), point.price, "", false, point.date.toString())
                }
                AppCard(gap = UiMetrics.tightGap) {
                    FreshCutSectionTitle(if (category.id == "fuel") "Динамика цен на топливо" else "Динамика цен")
                    PriceChart(series, zone, { "" }, compact = true, sourceLabel = "Средняя цена за день")
                }
            }
            if (loading && page == null) item { FreshCutLoading("Загрузка расходов…", compact = true) }
            error?.let { message -> item {
                SheetFormError(message)
                FreshCutSecondaryButton("Повторить", { request++ }, enabled = !loading)
            } }
            if (!loading && page?.count == 0L && error == null) item {
                FreshCutEmptyState(R.drawable.ic_receipt, "Расходов пока нет",
                    description = if (filters.isNotEmpty() || target != null) "Измените фильтры" else null,
                    fillAvailable = false)
                if (canAdd && filters.isEmpty() && target == null) FreshCutSecondaryButton(
                    "Добавить расход", { setAdding(true) })
            }
            if (entries.isNotEmpty()) item(key = "history-title") { FreshCutSectionTitle("История расходов") }
            items(entries, key = { it.id }) { row ->
                ExpenseHistoryCard(category, row, directory, config.account, loading,
                    onEdit = { editing = row },
                    onDelete = { deleteError = null; deleting = row })
            }
            if (page?.hasMore == true) item {
                FreshCutSecondaryButton("Показать ещё", { if (!loading) entries.lastOrNull()?.let { before -> scope.launch { load(before) } } },
                    enabled = !loading)
            }
        }
        if (adding || editing != null) key(editing?.id) {
            ExpenseEntrySheet(cloud, config, category, directory, editing,
                onDismiss = { setAdding(false); editing = null }, onSaved = { setAdding(false); editing = null; request++ })
        }
        deleting?.let { row ->
            AppSheet(onDismissRequest = { if (!deletingBusy) { deleting = null; request++ } },
                required = deletingBusy, containerColor = p.sheet, title = { SheetHeader("Удалить расход?") },
                text = { Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                    Text("${row.date.format(ledgerDate)} · ${formatUiMoney(row.amount)}", color = p.text)
                    SheetFormError(deleteError)
                } },
                confirmButton = { SheetActionButton(destructive = true, enabled = !deletingBusy, onClick = {
                    deletingBusy = true; deleteError = null
                    scope.launch {
                        try { cloud.deleteExpense(category.id, row); deleting = null; request++ }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { deleteError = "Не удалось удалить расход. Обновите журнал." }
                        finally { deletingBusy = false }
                    }
                }) { Text("Удалить") } })
        }
    }
    directoryField?.let { field ->
        ExpenseDirectorySheet(cloud, config, category, field,
            onDismiss = { directoryField = null },
            onSelect = { row -> filters = filters + (field.key to row.id); directoryField = null })
    }
}

@Composable
private fun ExpenseHistoryCard(
    category: ExpenseCategory,
    row: LedgerExpense,
    directory: CloudDirectory,
    account: String,
    loading: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val p = LocalPalette.current
    var menu by remember(row.id) { mutableStateOf(false) }
    val shape = RoundedCornerShape(UiMetrics.cardRadius)
    val amount = formatUiMoney(row.amount)
    val quantityField = category.quantity
    val volume = quantityField?.let { row.attributes[it.key]?.toBigDecimalOrNull() }
    val unit = quantityField?.unit?.ifBlank { "ед." }.orEmpty()
    val rate = expenseUnitPrice(row.amount, volume)
    AppCard(modifier = Modifier.border(1.dp, p.line, shape).clickable(enabled = !loading, onClick = onEdit),
        gap = UiMetrics.tightGap) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val stacked = maxWidth < 220.dp || LocalDensity.current.fontScale >= UiMetrics.stackedFontScale
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(UiMetrics.tightGap)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(UiMetrics.tightGap)) {
                    Text(row.date.format(ledgerDate), color = p.textSecondary, style = UiTextStyles.bodySmall)
                    if (stacked) Text(amount, color = p.text, style = UiTextStyles.panelTitle)
                }
                if (!stacked) Text(amount, color = p.text, style = UiTextStyles.panelTitle, maxLines = 1)
                Box {
                    FreshCutToolbarAction(R.drawable.ic_more, "Действия с расходом", { menu = true },
                        enabled = !loading, quiet = true, tint = p.textSecondary, iconSize = 20.dp)
                    AppDropdownMenu(menu, { menu = false }) {
                        AppDropdownMenuItem(text = { Text("Редактировать") }, onClick = { menu = false; onEdit() })
                        AppDropdownMenuItem(text = { Text("Удалить") }, onClick = { menu = false; onDelete() })
                    }
                }
            }
        }
        if (category.id == "fuel") {
            val station = category.directory.firstOrNull { it.key == "station" && it.id == row.attributes["station"] }?.name
            val fuel = row.attributes["fuel"]
            val title = listOfNotNull(station ?: row.attributes["station"]?.let { "Неизвестная заправка" }, fuel)
                .filter { it.isNotBlank() }.joinToString(" · ")
            if (title.isNotBlank()) Text(title, color = p.text, style = UiTextStyles.bodyStrong)
        } else category.fields.filter { it.key != quantityField?.key }.forEach { field ->
            row.attributes[field.key]?.let { value ->
                Text("${field.label}: ${category.display(field, value)}", color = p.text, style = UiTextStyles.bodySmall)
            }
        }
        if (volume != null) {
            val calculation = listOfNotNull("${quantityInput(volume)} $unit",
                rate?.let { "${formatUiMoney(it)}/$unit" }).joinToString(" × ")
            Text(calculation, color = p.textSecondary, style = UiTextStyles.bodySmall)
        }
        if (row.userId != account) Text(userLabel(directory, row.userId), color = p.textSecondary, style = UiTextStyles.caption)
    }
}

@Composable
private fun ExpenseEntrySheet(cloud: SupabaseCloud, config: ExpenseConfig, category: ExpenseCategory,
    directory: CloudDirectory, original: LedgerExpense?, onDismiss: () -> Unit, onSaved: () -> Unit) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    val choices = (category.writableUsers(config.account, config.administrator) + listOfNotNull(original?.userId))
        .distinct().sortedWith(compareByDescending<String> { it == config.account }.thenBy { userLabel(directory, it) })
    if (choices.isEmpty()) return
    val quantityField = category.quantity
    val initial = category.fields.associate { f -> f.key to (original?.attributes?.get(f.key) ?: f.defaultValue) }
    var attrs by remember { mutableStateOf(initial) }
    var target by rememberSaveable { mutableStateOf(original?.userId ?: choices.first()) }
    var date by rememberSaveable { mutableStateOf((original?.date ?: LocalDate.now()).format(ledgerDate)) }
    var amount by rememberSaveable { mutableStateOf(original?.amount?.let(::moneyInput).orEmpty()) }
    var draft by rememberSaveable(stateSaver = listSaver<ExpenseInputDraft, String>(
        save = { listOf(it.quantity, it.price, it.amount) + it.sources.map { field -> field.name } },
        restore = { ExpenseInputDraft(it[0], it[1], it[2], it.drop(3).map(ExpenseInputField::valueOf)) },
    )) {
        mutableStateOf(if (original != null && quantityField != null)
            ExpenseInputDraft.fromReceipt(original.amount, original.attributes[quantityField.key].orEmpty())
        else ExpenseInputDraft())
    }
    var entryId by rememberSaveable { mutableStateOf(original?.id ?: UUID.randomUUID().toString()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempted by rememberSaveable { mutableStateOf(false) }
    var newDirectory by remember { mutableStateOf<ExpenseField?>(null) }
    var newName by remember { mutableStateOf("") }
    var newDetail by remember { mutableStateOf("") }
    var addedDirectory by remember { mutableStateOf<List<ExpenseDirectoryEntry>>(emptyList()) }
    val directories = (category.directory + addedDirectory).distinctBy { it.id }
    val calculation = if (quantityField == null) null else draft.calculation
    val total = if (quantityField == null) parseSmokingAmount(amount) else calculation?.amount
    val values = attrs.filterValues { it.isNotBlank() }.mapValues { (key, value) ->
        val field = category.fields.first { it.key == key }
        if (field.kind == "decimal") parseExpenseQuantity(value)?.toPlainString() ?: value else value.trim()
    }.toMutableMap().apply {
        if (quantityField != null && calculation != null) put(quantityField.key, calculation.quantity.toPlainString())
    }
    val validFields = category.fields.all { field ->
        val value = values[field.key]
        if (value.isNullOrBlank()) !field.required else when (field.kind) {
            "decimal" -> parseExpenseQuantity(value) != null
            "choice" -> value in field.options
            "directory" -> directories.any { it.key == field.key && it.id == value }
            else -> value.length <= 200
        }
    }
    val day = parseSmokingDate(date, LocalDate.now())
    val locked = busy || attempted
    val dirty = if (original == null) amount.isNotBlank() || draft.sources.any { draft.text(it).isNotBlank() } || attrs != initial
        else total != original.amount || values != original.attributes || day != original.date || target != original.userId
    AppSheet(onDismissRequest = onDismiss, required = busy, hasUnsavedChanges = dirty, containerColor = p.sheet,
        title = { SheetHeader(if (original == null) category.name else "Редактировать расход") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.sectionGap)) {
                SheetTextField(date, { date = it.take(10) }, "Дата (ДД.ММ.ГГГГ)", readOnly = locked)
                category.fields.filter { it.key != quantityField?.key }.forEach { field ->
                    val value = attrs[field.key].orEmpty()
                    when (field.kind) {
                        "choice" -> if (locked) SheetTextField(value, {}, field.label, readOnly = true)
                        else {
                            val options = (if (field.required) emptyList() else listOf("")) + field.options
                            FilterSelect(field.label, value.ifBlank { "Выберите" }, options.map { it.ifBlank { "Не указано" } }) {
                                attrs = attrs + (field.key to options[it])
                            }
                        }
                        "directory" -> {
                            val rows = directories.filter { it.key == field.key && (it.active || it.id == value) }
                            val label = rows.firstOrNull { it.id == value }?.label ?: "Выберите"
                            if (locked) SheetTextField(label, {}, field.label, readOnly = true)
                            else {
                                val options = rows.map { it.id to it.label } + ("new" to "Добавить карточку") +
                                    if (field.required) emptyList() else listOf("" to "Не указано")
                                FilterSelect(field.label, label, options.map { it.second }) { index ->
                                    val id = options[index].first
                                    if (id == "new") { newDirectory = field; newName = ""; newDetail = "" }
                                    else { attrs = attrs + (field.key to id); newDirectory = null }
                                }
                            }
                            if (newDirectory?.key == field.key) {
                                SheetTextField(newName, { newName = it.take(120) }, "Название", readOnly = busy)
                                SheetTextField(newDetail, { newDetail = it.take(200) }, "Адрес / описание", readOnly = busy)
                                FreshCutSecondaryButton("Сохранить карточку", {
                                    busy = true; error = null
                                    scope.launch {
                                        try {
                                            val item = cloud.addExpenseDirectory(category.id, field.key, newName, newDetail)
                                            addedDirectory = addedDirectory + item; attrs = attrs + (field.key to item.id); newDirectory = null
                                        } catch (e: CancellationException) { throw e }
                                        catch (_: Exception) { error = "Не удалось сохранить карточку." }
                                        finally { busy = false }
                                    }
                                }, enabled = !busy && newName.isNotBlank())
                            }
                        }
                        else -> SheetTextField(value, { attrs = attrs + (field.key to it.take(200)) }, field.label,
                            keyboardOptions = KeyboardOptions(keyboardType = if (field.kind == "decimal") KeyboardType.Decimal else KeyboardType.Text),
                            readOnly = locked)
                    }
                }
                if (quantityField != null) {
                    val unit = quantityField.unit.ifBlank { "ед." }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(UiMetrics.gap),
                        verticalAlignment = Alignment.Bottom) {
                        Box(Modifier.weight(1f)) {
                            SheetTextField(draft.text(ExpenseInputField.QUANTITY),
                                { draft = draft.edit(ExpenseInputField.QUANTITY, it.take(12)); error = null },
                                quantityField.label,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), readOnly = locked)
                        }
                        Box(Modifier.weight(1f)) {
                            SheetTextField(draft.text(ExpenseInputField.PRICE),
                                { draft = draft.edit(ExpenseInputField.PRICE, it.take(10)); error = null },
                                "Цена за $unit, ₽",
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), readOnly = locked)
                        }
                    }
                    SheetTextField(draft.text(ExpenseInputField.AMOUNT),
                        { draft = draft.edit(ExpenseInputField.AMOUNT, it.take(10)); error = null },
                        "Сумма, ₽", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), readOnly = locked)
                } else SheetTextField(amount, { amount = it.take(10) }, "Сумма, ₽",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), readOnly = locked)
                if (config.administrator && !locked) FilterSelect("Пользователь", userLabel(directory, target),
                    choices.map { userLabel(directory, it) }) { target = choices[it] }
                else SheetTextField(userLabel(directory, target), {}, "Пользователь", readOnly = true)
                if (date.isNotBlank() && day == null) SheetFormError("Проверьте дату.")
                SheetFormError(error)
            }
        }, confirmButton = {
            SheetSaveAction(valid = day != null && total != null && validFields && target in choices && newDirectory == null,
                busy = busy, label = if (attempted) "Повторить сохранение" else "Сохранить", onSave = {
                    val validDate = day ?: return@SheetSaveAction
                    val validAmount = total ?: return@SheetSaveAction
                    if (busy) return@SheetSaveAction
                    attempted = true; busy = true; error = null
                    scope.launch {
                        try { cloud.saveExpense(category.id, entryId, target, validDate, validAmount, values, original); onSaved() }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { error = "Не удалось сохранить расход. Проверьте подключение или обновите журнал." }
                        finally { busy = false }
                    }
                })
        })
}


@Composable
private fun ExpenseDirectorySheet(
    cloud: SupabaseCloud,
    config: ExpenseConfig,
    category: ExpenseCategory,
    field: ExpenseField,
    onDismiss: () -> Unit,
    onSelect: (ExpenseDirectoryEntry) -> Unit,
) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    val canAdd = category.active && (config.administrator || category.writableUsers(config.account, false).isNotEmpty())
    val canManage = category.active && config.administrator
    var creating by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<ExpenseDirectoryEntry?>(null) }
    var archiving by remember { mutableStateOf<ExpenseDirectoryEntry?>(null) }
    var name by remember { mutableStateOf("") }
    var detail by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val formOpen = creating || editing != null
    fun reset() {
        creating = false
        editing = null
        archiving = null
        name = ""
        detail = ""
        error = null
    }
    fun submit(action: suspend () -> Unit) {
        busy = true
        error = null
        scope.launch {
            try {
                action()
                reset()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "Не удалось сохранить изменения. Проверьте подключение и отсутствие дубликатов."
            } finally {
                busy = false
            }
        }
    }
    AppSheet(
        onDismissRequest = { if (!busy) { if (formOpen || archiving != null) reset() else onDismiss() } },
        required = busy,
        hasUnsavedChanges = formOpen && (name != (editing?.name ?: "") || detail != (editing?.detail ?: "")),
        containerColor = p.sheet,
        title = { SheetHeader(if (category.id == "fuel") "Заправки" else field.label) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                if (formOpen) {
                    SheetTextField(name, { name = it.take(120) }, "Название", readOnly = busy)
                    SheetTextField(detail, { detail = it.take(200) }, "Адрес / описание", readOnly = busy)
                    SheetSaveAction(valid = name.isNotBlank(), busy = busy, onSave = {
                        val row = editing
                        submit {
                            if (row == null) cloud.addExpenseDirectory(category.id, field.key, name.trim(), detail.trim())
                            else cloud.manageExpenseDirectory(category.id, row, name.trim(), detail.trim(), row.active)
                        }
                    })
                    FreshCutSecondaryButton("Отмена", { reset() }, enabled = !busy)
                } else if (archiving != null) {
                    val row = archiving
                    if (row != null) {
                        Text(if (row.active) "Убрать «${row.name}» из списка? История расходов сохранится."
                            else "Вернуть «${row.name}» в список?", color = p.text)
                        SheetActionButton(destructive = row.active, enabled = !busy, onClick = {
                            submit { cloud.manageExpenseDirectory(category.id, row, row.name, row.detail, !row.active) }
                        }) { Text(if (row.active) "Удалить" else "Восстановить") }
                        FreshCutSecondaryButton("Отмена", { reset() }, enabled = !busy)
                    }
                } else {
                    if (canAdd) FreshCutSecondaryButton("Добавить карточку", {
                        reset()
                        creating = true
                    }, enabled = !busy)
                    val rows = category.directory.filter { it.key == field.key && (it.active || canManage) }
                    if (rows.isEmpty()) FreshCutEmptyState(R.drawable.ic_store, "Карточек пока нет", compact = true, fillAvailable = false)
                    rows.forEach { row ->
                        var menu by remember(row.id) { mutableStateOf(false) }
                        FreshCutListRow(R.drawable.ic_store, row.name,
                            listOf(row.detail, if (row.active) "" else "В архиве").filter { it.isNotBlank() }.joinToString(" · "),
                            onClick = { if (row.active) onSelect(row) },
                            showChevron = row.active,
                            trailing = {
                                if (canManage) Box {
                                    FreshCutToolbarAction(R.drawable.ic_more, "Действия с карточкой", { menu = true },
                                        enabled = !busy, quiet = true, tint = p.textSecondary, iconSize = 20.dp)
                                    AppDropdownMenu(menu, { menu = false }) {
                                        AppDropdownMenuItem(text = { Text("Редактировать") }, onClick = {
                                            menu = false
                                            reset()
                                            editing = row
                                            name = row.name
                                            detail = row.detail
                                        })
                                        AppDropdownMenuItem(text = { Text(if (row.active) "Удалить" else "Восстановить") }, onClick = {
                                            menu = false
                                            reset()
                                            archiving = row
                                        })
                                    }
                                }
                            })
                    }
                }
                SheetFormError(error)
            }
        })
}
