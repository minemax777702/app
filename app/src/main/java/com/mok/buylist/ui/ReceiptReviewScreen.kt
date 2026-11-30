package com.mok.buylist.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mok.buylist.data.*
import com.mok.buylist.ui.theme.LocalPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ReceiptReviewScreen(initialArchive: ArchivedList, viewModel: ShoppingViewModel, onBack: () -> Unit) {
    val liveArchive by viewModel.archive.collectAsStateWithLifecycle()
    val archive = liveArchive.firstOrNull { it.uid == initialArchive.uid } ?: initialArchive
    val p = LocalPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val allReceipts by viewModel.archiveReceipts.collectAsStateWithLifecycle(initialValue = emptyList())
    val allLinks by viewModel.archiveReceiptLinks.collectAsStateWithLifecycle(initialValue = emptyList())
    val receipts = allReceipts.filter { it.archiveUid == archive.uid && !it.deleted }
    var selectedKey by rememberSaveable(archive.uid) { mutableStateOf<String?>(null) }
    var showAppReceipt by rememberSaveable(archive.uid) { mutableStateOf(true) }
    val selectedReceipt = receipts.firstOrNull { it.key == selectedKey }
    val document = remember(selectedReceipt) { selectedReceipt?.let { runCatching { parseReceiptJson(it.json) }.getOrNull() } }
    var pendingStore by remember { mutableStateOf("") }
    var pending by remember(archive.uid) { mutableStateOf<ReceiptDocument?>(null) }
    var busy by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf<String?>(null) }
    var choosing by remember { mutableStateOf<Int?>(null) }
    var adding by remember { mutableStateOf<Int?>(null) }
    var printSource by remember { mutableStateOf<Int?>(null) }
    var removeExtra by remember { mutableStateOf<Pair<ArchivedList, ReceiptCandidate>?>(null) }
    val stores by viewModel.stores.collectAsStateWithLifecycle()
    val effectiveLinks = remember(allReceipts, allLinks) { effectiveReceiptLinks(allReceipts, allLinks) }
    val overrides = effectiveLinks.filter { it.receiptKey == selectedKey }.associate { it.lineIndex to it.eventIds }
    var splitIndex by remember { mutableStateOf<Int?>(null) }
    var editReceiptStore by remember { mutableStateOf(false) }
    data class ReviewConfirmation(val archive: ArchivedList, val receipt: ReceiptDocument, val changes: List<ReceiptChange>, val confirmed: Map<Int, String>)
    var confirmation by remember { mutableStateOf<ReviewConfirmation?>(null) }
    var detach by remember { mutableStateOf(false) }
    var scanner by remember { mutableStateOf(false) }
    var qr by remember { mutableStateOf("") }
    var tokenAvailable by remember { mutableStateOf(false) }
    var tokenSettings by remember { mutableStateOf(false) }
    val lentaCodes by viewModel.lenta.barcodeRows.collectAsStateWithLifecycle()
    val ownCodes by viewModel.customBarcodes.collectAsStateWithLifecycle()
    val codes = remember(lentaCodes, ownCodes) {
        lentaCodes.filterNot { it.deleted }.groupBy { "lenta:" + it.productId }.mapValues { (_, rows) -> rows.map { it.code }.toSet() } +
            ownCodes.filterNot { it.deleted }.groupBy { "custom:" + it.productId }.mapValues { (_, rows) -> rows.map { it.code }.toSet() }
    }
    LaunchedEffect(archive.uid) {
        try {
            viewModel.prepareReceipts()
            tokenAvailable = viewModel.hasReceiptApiToken()
        }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { message = "Не удалось прочитать чек или настройки API" }
        finally { busy = false }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !busy) scope.launch {
            busy = true; message = null
            try {
                pending = withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openInputStream(uri) ?: error("Файл недоступен")
                    stream.use { input ->
                        val bytes = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val size = input.read(buffer)
                            if (size < 0) break
                            require(bytes.size() + size <= 2_000_000) { "Слишком большой файл" }
                            bytes.write(buffer, 0, size)
                        }
                        parseReceiptJson(bytes.toString("UTF-8").removePrefix("\uFEFF"))
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = e.message?.take(200) ?: "Не удалось импортировать чек" }
            finally { busy = false }
        }
    }
    val lines = remember(document) { document?.let(::receiptLines).orEmpty() }
    val candidates = remember(archive, codes, selectedReceipt, allReceipts, allLinks) {
        selectedReceipt?.let { availableReceiptPurchases(archive, it, allReceipts, allLinks, codes) }.orEmpty()
    }
    val excluded = remember(document?.key) { mutableStateMapOf<Int, Boolean>() }
    val confirmed = overrides.toMap().toMutableMap()
    document?.let { receipt -> lines.indices.forEach { index ->
        val id = receiptEntryId(receipt, index)
        candidates.firstOrNull { candidate -> candidate.events.any { it.id == id } }?.let { confirmed[index] = it.key }
    } }
    val mapping = suggestedReceiptMatches(lines, candidates, confirmed)
    val comparisons = lines.mapIndexed { index, line ->
        val key = mapping[index]
        val candidate = candidates.firstOrNull { it.key == key && mapping.values.count { value -> value == key } == 1 }
        compareMultiReceiptLine(line, candidate, receipts.size > 1)
    }
    val changes = comparisons.flatMapIndexed { index, result ->
        if (result.differs && excluded[index] != true) result.changes.orEmpty() else emptyList()
    }
    val missing = comparisons.count { it.candidate == null }
    val differences = comparisons.count { it.differs }
    val unmatched = candidates.filter { candidate -> comparisons.none { it.candidate?.key == candidate.key } }
    fun amount(line: ReceiptLine): String = line.amount.stripTrailingZeros().toPlainString().replace('.', ',') +
        when (line.unit) { 0 -> " шт."; 11 -> " кг"; else -> " ед. (код ${line.unit})" }
    fun oldAmount(candidate: ReceiptCandidate): String = if (candidate.weighted) formatUiWeight(candidate.grams.toLong())
        else "${candidate.quantity} шт."
    fun saveLink(index: Int, key: String) {
        val receipt = document ?: return
        scope.launch {
            if (viewModel.saveReceiptLink(archive.uid, receipt, index, key)) {
                choosing = null
            } else message = "Не удалось сохранить соответствие"
        }
    }
    fun openService(url: String) {
        try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (_: Exception) { message = "Не удалось открыть браузер" }
    }
    fun copyQr() {
        if (qr.isNotBlank()) {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("QR чека", qr))
        }
    }

    fun fetchOnline() {
        val fiscal = parseFiscalQr(qr) ?: return
        if (!tokenAvailable) { tokenSettings = true; return }
        scope.launch {
            busy = true; message = null
            try { pending = viewModel.fetchReceipt(fiscal) }
            catch (e: CancellationException) { throw e }
            catch (e: ReceiptApiException) { message = e.message }
            catch (_: Exception) { message = "Не удалось получить чек. Проверьте подключение и повторите" }
            finally { busy = false }
        }
    }

    if (showAppReceipt && !busy) {
        ReceiptPrintScreen(archiveReceiptPrint(archive, stores), "Чеки похода", onBack = {
            if (selectedKey != null) showAppReceipt = false else onBack()
        }, tabs = {
            FreshCutTabs(listOf("Чек приложения", "Кассовые чеки"), 0,
                { if (it == 1) { selectedKey = null; showAppReceipt = false } }, Modifier.padding(horizontal = 20.dp))
        })
        return
    }
    printSource?.let { source ->
        val print = if (source == 1) document?.let(::fiscalReceiptPrint) else archiveReceiptPrint(archive, stores)
        if (print != null) {
            ReceiptPrintScreen(print, if (source == 1) "Кассовый чек" else "Чек приложения", onBack = { printSource = null })
            return
        }
    }
    BackHandler(enabled = !busy) { if (document != null) selectedKey = null else onBack() }
    Column(Modifier.fillMaxSize().background(p.background).navigationBarsPadding()) {
        SubScreenHeader(if (document == null) "Чеки похода" else "Сверка чека", { if (!busy) { if (document != null) selectedKey = null else onBack() } })
        if (document == null) FreshCutTabs(listOf("Чек приложения", "Кассовые чеки"), 1,
            { if (it == 0 && !busy) showAppReceipt = true }, Modifier.padding(horizontal = 20.dp))
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (busy) item { FreshCutLoading("Обработка чека…", compact = true) }
            if (document == null) {
                if (receipts.isNotEmpty()) item {
                    FreshCutDetailLine("Магазинов", receipts.map { it.storeId }.distinct().size.toString())
                    FreshCutDetailLine("Чеков", receipts.size.toString())
                    FreshCutDetailLine("Сумма чеков", receiptMoney(receipts.sumOf { runCatching { parseReceiptJson(it.json).total }.getOrDefault(0L) }))
                    FreshCutDetailLine("Сумма архива", receiptMoney(archivedPurchaseTotal(archive).kopecks))
                }
                receipts.groupBy { it.storeId }.forEach { (storeId, group) ->
                    item(key = "store:$storeId") {
                        val shopName = stores.firstOrNull { it.id == storeId }?.name ?: "Магазин не указан"
                        FreshCutSectionTitle(shopName)
                        FreshCutDetailLine("Чеков: ${group.size}", receiptMoney(group.sumOf { runCatching { parseReceiptJson(it.json).total }.getOrDefault(0L) }))
                    }
                    itemsIndexed(group, key = { _, row -> row.key }) { _, row ->
                        val data = remember(row) { runCatching { parseReceiptJson(row.json) }.getOrNull() }
                        if (data != null) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(UiMetrics.featureCardRadius)).background(p.card).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val reserved = effectiveLinks.filter { it.receiptKey == row.key && it.ids.isNotEmpty() }
                            val options = availableReceiptPurchases(archive, row, allReceipts, allLinks, codes)
                            val linesForReceipt = receiptLines(data)
                            val complete = reserved.count { link -> linesForReceipt.getOrNull(link.lineIndex)?.let { line -> options.firstOrNull { it.key == link.eventIds }?.let { !compareReceiptLine(line, it).differs } } == true }
                            Text("Чек № " + data.fd, color = p.text, fontWeight = FontWeight.SemiBold)
                            Text(data.date + " · " + receiptMoney(data.total), color = p.textSecondary, fontSize = 13.sp)
                            Text(if (complete == linesForReceipt.size) "Сверен" else "Сверено: $complete из ${linesForReceipt.size}", color = p.textSecondary, fontSize = 12.sp)
                            FreshCutSecondaryButton("Открыть чек", { selectedKey = row.key }, enabled = !busy)
                        }
                    }
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FreshCutSectionTitle("Добавить чек")
                        Text("Сканируйте QR-код и получите чек через API или импортируйте JSON.", color = p.textSecondary, fontSize = 14.sp)
                        SheetActionButton(enabled = !busy, onClick = { scanner = true }) {
                            Text(if (qr.isBlank()) "Сканировать QR чека" else "Сканировать другой чек")
                        }
                        if (qr.isNotBlank()) {
                            Text("QR распознан", color = p.textSecondary, fontSize = 13.sp)
                            SheetActionButton(enabled = !busy, onClick = ::fetchOnline) { Text("Получить чек") }
                        }
                        FreshCutSecondaryButton(if (tokenAvailable) "Настройки API" else "Подключить API", { tokenSettings = true }, enabled = !busy)
                        FreshCutSectionTitle("Другие способы")
                        FreshCutSecondaryButton("Проверка чека в браузере", { copyQr(); openService("https://proverkacheka.com/") }, enabled = !busy)
                        FreshCutSecondaryButton("Импортировать JSON", { pick.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }, enabled = !busy)
                        FreshCutSecondaryButton("Такском", { openService("https://receipt.taxcom.ru/") }, enabled = !busy)
                    }
                }
            } else {
                item {
                    val receipt = document
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(UiMetrics.featureCardRadius)).background(p.card).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(receipt.seller.ifBlank { "Кассовый чек" }, color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                        Text(receipt.date, color = p.textSecondary, fontSize = 12.sp)
                        FreshCutDetailLine("По чеку", formatUiMoney(receipt.total))
                        val matchedTotal = comparisons.mapNotNull { it.candidate?.sum }.sum()
                        FreshCutDetailLine("Сопоставлено с чеком", receiptMoney(matchedTotal))
                        FreshCutDetailLine("Разница", receiptMoney(matchedTotal - receipt.total))
                        FreshCutSecondaryButton("Все чеки похода", { selectedKey = null }, enabled = !busy)
                        FreshCutSecondaryButton("Магазин: " + (stores.firstOrNull { it.id == selectedReceipt?.storeId }?.name ?: "Не указан"), {
                            pendingStore = stores.firstOrNull { it.id == selectedReceipt?.storeId }?.name ?: receipt.seller.take(100)
                            editReceiptStore = true
                        }, enabled = !busy)
                        if (allLinks.any { it.receiptKey == selectedKey && it.eventIds.isNotBlank() && it !in effectiveLinks })
                            Text("Есть конфликт привязок с другим устройством. Проверьте соответствия.", color = p.error, fontSize = 13.sp)
                        FreshCutSecondaryButton("Чек приложения", { showAppReceipt = true }, enabled = !busy)
                        FreshCutSecondaryButton("Кассовый чек", { printSource = 1 }, enabled = !busy)
                        Text("Расхождений: $differences · Без соответствия: $missing", color = if (differences > 0) p.error else p.accent, fontSize = 14.sp)
                        TextButton(onClick = { detach = true }, enabled = !busy) { Text("Открепить чек", color = p.textSecondary) }
                    }
                }
                itemsIndexed(lines, key = { index, _ -> index }) { index, line ->
                    val result = comparisons[index]
                    val candidate = result.candidate
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(UiMetrics.nestedRadius))
                        .background(if (result.differs) p.error.copy(alpha = 0.08f) else p.card).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(line.name, color = p.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        val resolved = candidate?.let { line.forCandidate(it) } ?: line
                        Text("Чек: ${amount(resolved)} × ${formatUiMoney(line.price)}${if (resolved.weighted) "/кг" else ""} = ${formatUiMoney(line.sum)}", color = p.text, fontSize = 13.sp)
                        if (candidate != null) {
                            Text("Архив: ${candidate.name}", color = p.textSecondary, fontSize = 12.sp)
                            val oldPrices = candidate.events.map { it.unitPrice }.distinct()
                                .joinToString(" / ") { it?.let(::formatUiMoney) ?: "Без цены" }
                            Text("${oldAmount(candidate)} × $oldPrices = ${candidate.sum?.let(::formatUiMoney) ?: "Без цены"}",
                                color = if (result.differs) p.error else p.textSecondary, fontSize = 13.sp)
                        }
                        Text(result.issue ?: if (result.differs) "Есть расхождение" else "Совпадает",
                            color = if (result.differs) p.error else p.accent, fontSize = 12.sp)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { choosing = index }, enabled = !busy, modifier = Modifier.weight(1f)) {
                                Text(if (candidate == null) "Выбрать товар" else "Изменить соответствие", color = p.text)
                            }
                            if (result.differs && result.changes != null) {
                                Checkbox(checked = excluded[index] != true, enabled = !busy,
                                    onCheckedChange = { excluded[index] = !it })
                                Text("Исправить", color = p.text, fontSize = 12.sp)
                            }
                        }
                        if (canSplitReceiptLine(line, candidate)) FreshCutSecondaryButton("Выделить часть покупки для чека", { splitIndex = index }, enabled = !busy)
                        if (candidate == null) FreshCutSecondaryButton("Найти или создать товар", { adding = index }, enabled = !busy)
                    }
                }
                if (unmatched.isNotEmpty()) {
                    item { FreshCutSectionTitle("Не привязано к этому чеку") }
                    itemsIndexed(unmatched, key = { _, candidate -> "extra:" + candidate.key }) { _, candidate ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("${candidate.name} · ${oldAmount(candidate)} · ${candidate.sum?.let(::formatUiMoney) ?: "Без цены"}", color = p.text, fontSize = 13.sp)
                            Text("Покупка может относиться к другому чеку.", color = p.textSecondary, fontSize = 12.sp)
                        }
                    }
                }
                item { Text("Недостающие позиции можно добавить вручную. Цена каталога не изменится.",
                    color = p.textSecondary, fontSize = 12.sp) }
            }
            message?.let { issue -> item { Text(issue, color = p.text, fontSize = 14.sp) } }
        }
        if (document != null) Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            SheetActionButton(enabled = !busy && (changes.isNotEmpty() || comparisons.any { it.candidate != null && !it.differs }), onClick = {
                val receipt = document
                val links = comparisons.mapIndexedNotNull { index, result ->
                    val candidate = result.candidate ?: return@mapIndexedNotNull null
                    if (!result.differs || (result.changes != null && excluded[index] != true)) index to candidate.key else null
                }.toMap()
                confirmation = ReviewConfirmation(archive, receipt, changes.toList(), links)
            }) {
                Text("Подтвердить сверку · ${changes.size} исправлений")
            }
        }
    }
    if (editReceiptStore && document != null) AppSheet(onDismissRequest = { editReceiptStore = false }, containerColor = p.sheet,
        title = { SheetHeader("Магазин чека") }, text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SheetTextField(pendingStore, { pendingStore = it.take(100) }, "Магазин")
            if (stores.isNotEmpty()) FreshCutSegments(stores.map { it.name }, stores.indexOfFirst { it.name == pendingStore }, { pendingStore = stores[it].name })
        } }, confirmButton = { SheetActionButton(enabled = pendingStore.isNotBlank(), onClick = {
            val receipt = document
            editReceiptStore = false
            scope.launch { busy = true; try { message = viewModel.attachReceipt(archive.uid, receipt, pendingStore) }
                catch (e: CancellationException) { throw e } catch (_: Exception) { message = "Не удалось сохранить магазин" } finally { busy = false } }
        }) { Text("Сохранить") } })
    splitIndex?.let { index ->
        val receipt = document
        val candidate = comparisons.getOrNull(index)?.candidate
        if (receipt != null && candidate != null && canSplitReceiptLine(lines[index], candidate)) AppSheet(onDismissRequest = { splitIndex = null }, containerColor = p.sheet,
            title = { SheetHeader("Разделить покупку?") },
            text = { Text("В этот чек попадёт " + amount(lines[index].forCandidate(candidate)) + ". Остаток останется в архиве для другого чека.", color = p.text) },
            confirmButton = { SheetActionButton(onClick = {
                splitIndex = null
                scope.launch { busy = true; try { message = viewModel.splitReceiptPurchase(archive, receipt, index, candidate.events.single().id) ?: "Покупка разделена" }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { message = "Не удалось разделить покупку" } finally { busy = false } }
            }) { Text("Разделить") } })
    }
    if (scanner) ReceiptQrSheet(onDismiss = { scanner = false }, onCode = { code -> qr = code; scanner = false })
    if (tokenSettings) ReceiptApiSettingsSheet(tokenAvailable, onDismiss = { tokenSettings = false },
        onOpenService = { openService("https://proverkacheka.com/") },
        onSave = { token -> viewModel.saveReceiptApiToken(token); tokenAvailable = true },
        onRemove = { viewModel.removeReceiptApiToken(); tokenAvailable = false })
    pending?.let { receipt ->
        LaunchedEffect(receipt.key) { pendingStore = receipt.seller.take(100) }
        AppSheet(onDismissRequest = { pending = null }, containerColor = p.sheet,
            title = { SheetHeader("Прикрепить чек?") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${receipt.seller}\n${receipt.date}\n${formatUiMoney(receipt.total)} · ${receipt.lines.size} позиций", color = p.text)
                SheetTextField(pendingStore, { pendingStore = it.take(100) }, "Магазин")
                if (stores.isNotEmpty()) FreshCutSegments(stores.map { it.name }, stores.indexOfFirst { it.name == pendingStore }, { pendingStore = stores[it].name })
            } },
            confirmButton = { SheetActionButton(enabled = pendingStore.isNotBlank(), onClick = {
                pending = null
                scope.launch {
                    busy = true
                    try {
                        val error = viewModel.attachReceipt(archive.uid, receipt, pendingStore)
                        if (error == null) selectedKey = receipt.key else message = error
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { message = "Не удалось прикрепить чек" }
                    finally { busy = false }
                }
            }) { Text("Прикрепить") } })
    }
    choosing?.let { index ->
        val line = lines.getOrNull(index)
        if (line != null) AppSheet(onDismissRequest = { choosing = null }, containerColor = p.sheet,
            title = { SheetHeader("Выберите товар") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(line.name, color = p.text, fontWeight = FontWeight.SemiBold)
                    FreshCutSecondaryButton("Нет соответствия", { saveLink(index, "") })
                    if (comparisons[index].candidate == null) FreshCutSecondaryButton("Найти или создать товар", { choosing = null; adding = index })
                    val available = candidates.filter { candidate -> (line.unit == -1 || candidate.weighted == line.weighted || candidate.events.size == 1) &&
                        mapping.none { (other, key) -> other != index && key == candidate.key } }
                        .sortedBy { receiptMatchRank(line, it) }
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                        itemsIndexed(available, key = { _, candidate -> candidate.key }) { _, candidate ->
                            TextButton(onClick = { saveLink(index, candidate.key) }) {
                                Text("${candidate.name} · ${oldAmount(candidate)} · ${candidate.sum?.let(::formatUiMoney) ?: "Без цены"}", color = p.text)
                            }
                        }
                    }
                }
            }, confirmButton = null)
    }
    adding?.let { index ->
        val receipt = document
        val line = lines.getOrNull(index)
        if (receipt != null && line != null) ReceiptMissingProductSheet(line, viewModel, onDismiss = { adding = null }, onAdd = { product, customId, name, code, weighted ->
            val error = viewModel.addReceiptPurchase(archive.uid, receipt, index, product, customId, name, code, weighted)
            if (error == null) { adding = null; message = "Позиция добавлена в архив" }
            error
        })
    }
    confirmation?.let { (expected, receipt, selected, confirmed) ->
        AppSheet(onDismissRequest = { confirmation = null }, containerColor = p.sheet,
            title = { SheetHeader("Исправить покупки?") },
            text = { Text("Будут изменены ${selected.size} записей в архиве. Остальные покупки и каталог сохранятся.", color = p.text) },
            confirmButton = { SheetActionButton(onClick = {
                confirmation = null
                scope.launch {
                    busy = true
                    try {
                        message = viewModel.applyReceiptCorrections(expected, selected, receipt, confirmed) ?: "Сверка сохранена"
                    }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { message = "Не удалось сохранить изменения" }
                    finally { busy = false }
                }
            }) { Text("Исправить") } })
    }
    removeExtra?.let { (expected, candidate) ->
        AppSheet(onDismissRequest = { removeExtra = null }, containerColor = p.sheet,
            title = { SheetHeader("Удалить лишнюю покупку?") },
            text = { Text("${candidate.name}\n${oldAmount(candidate)} · ${candidate.sum?.let(::formatUiMoney) ?: "Без цены"}\nБудет удалена только запись покупки из архива, товар останется в каталоге.", color = p.text) },
            confirmButton = { SheetActionButton(destructive = true, onClick = {
                removeExtra = null
                scope.launch {
                    busy = true
                    try { message = viewModel.removeReceiptExtra(expected, candidate.events.map { it.id }.toSet()) ?: "Лишняя покупка удалена" }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { message = "Не удалось удалить покупку" }
                    finally { busy = false }
                }
            }) { Text("Удалить") } })
    }
    if (detach) AppSheet(onDismissRequest = { detach = false }, containerColor = p.sheet,
        title = { SheetHeader("Открепить чек?") },
        text = { Text("Чек будет откреплён от похода на всех устройствах. Уже исправленные покупки останутся в архиве.", color = p.text) },
        confirmButton = { SheetActionButton(destructive = true, onClick = {
            detach = false
            scope.launch {
                busy = true
                try {
                    val key = selectedKey ?: return@launch
                    if (viewModel.detachReceipt(archive.uid, key)) { selectedKey = null; message = null }
                    else message = "Не удалось открепить чек"
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { message = "Не удалось открепить чек" }
                finally { busy = false }
            }
        }) { Text("Открепить") } })
}
