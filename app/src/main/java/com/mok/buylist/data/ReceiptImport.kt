package com.mok.buylist.data

import com.mok.buylist.sync.barcodeMatches
import kotlinx.serialization.json.*
import java.math.BigDecimal

internal data class ReceiptLine(val name: String, val unit: Int, val amount: BigDecimal,
    val price: Long, val sum: Long, val barcode: String = "") {
    val weighted get() = unit == 11
    val supported get() = unit == 0 || unit == 11
    fun forCandidate(candidate: ReceiptCandidate): ReceiptLine = if (unit == -1) copy(unit = if (candidate.weighted) 11 else 0) else this
    val quantity get() = if (unit == 0) runCatching { amount.intValueExact() }.getOrNull()?.takeIf { it in 1..999 } else null
    val grams get() = if (weighted) runCatching { amount.movePointRight(3).intValueExact() }.getOrNull()?.takeIf { it in 1..999000 } else null
    fun computedTotal(): Long? = when {
        weighted -> grams?.let { priceForWeight(price, it) }
        unit == 0 -> quantity?.let { runCatching { Math.multiplyExact(price, it.toLong()) }.getOrNull() }
        else -> null
    }
}

internal data class ReceiptDocument(val fn: String, val fd: String, val fp: String,
    val date: String, val seller: String, val total: Long, val lines: List<ReceiptLine>) {
    val key get() = "$fn:$fd:$fp"
    /** Сохраняем только нужные реквизиты и товары, без контактов, кодов маркировки и rawData. */
    fun sanitizedJson(): String = buildJsonObject {
        put("fiscalDriveNumber", fn); put("fiscalDocumentNumber", fd); put("fiscalSign", fp)
        put("operationType", 1); put("dateTime", date); put("user", seller); put("totalSum", total)
        putJsonArray("items") { lines.forEach { line -> addJsonObject {
            put("name", line.name); put("itemsQuantityMeasure", line.unit); put("quantity", line.amount.toPlainString())
            put("price", line.price); put("sum", line.sum); if (line.barcode.isNotEmpty()) put("barcode", line.barcode)
        } } }
    }.toString()
}

private fun JsonObject.obj(key: String): JsonObject? = get(key) as? JsonObject
private fun JsonObject.value(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.money(key: String): Long = value(key)?.toLongOrNull()?.takeIf { it in 0..100_000_000_000L }
    ?: error("Некорректная сумма: $key")
private fun JsonObject.fiscal(key: String): String = value(key)?.trim()?.takeIf { it.length in 1..20 && it.all(Char::isDigit) }
    ?: error("Не найдены фискальные реквизиты: $key")

internal fun parseReceiptJson(raw: String): ReceiptDocument {
    require(raw.length <= 2_000_000) { "Слишком большой файл чека" }
    val root = Json.parseToJsonElement(raw) as? JsonObject ?: error("Ожидается JSON чека")
    val data = root.obj("data")
    val body = data?.obj("json") ?: root.obj("json") ?: data ?: root
    val receipt = body.obj("document")?.obj("receipt") ?: body.obj("receipt") ?: body
    require(receipt.value("operationType") == "1") { "Поддерживаются только чеки прихода" }
    val source = receipt["items"] as? JsonArray ?: error("В файле нет позиций чека")
    require(source.size in 1..1000) { "Некорректное число позиций" }
    val lines = source.map { element ->
        val row = element as? JsonObject ?: error("Некорректная позиция чека")
        val name = row.value("name")?.trim()?.takeIf { it.isNotEmpty() && it.length <= 512 }
            ?: error("Не указано название товара")
        val amount = row.value("quantity")?.toBigDecimalOrNull()?.takeIf {
            it.signum() > 0 && it <= BigDecimal("999000") && it.stripTrailingZeros().scale() <= 6
        } ?: error("Некорректное количество: $name")
        val unit = row.value("itemsQuantityMeasure")?.toIntOrNull()
            ?: row.value("measure")?.toIntOrNull()
            ?: when (row.value("measurementUnit")?.lowercase()?.trim()) {
                "шт", "шт.", "штука" -> 0
                "кг", "килограмм" -> 11
                else -> -1
            }
        val barcode = sequenceOf(row.value("gtin"), row.value("ean"), row.value("barcode"))
            .filterNotNull().firstOrNull { validProductBarcode(it) }.orEmpty()
        ReceiptLine(name, unit, amount, row.money("price"), row.money("sum"), barcode)
    }
    val total = receipt.money("totalSum")
    require(lines.sumOf { it.sum } == total) { "Сумма позиций не совпадает с итогом чека" }
    return ReceiptDocument(receipt.fiscal("fiscalDriveNumber"), receipt.fiscal("fiscalDocumentNumber"),
        receipt.fiscal("fiscalSign"), receipt.value("dateTime").orEmpty().take(80),
        receipt.value("user").orEmpty().take(200), total, lines)
}

internal fun receiptNameKey(value: String): String =
    Regex("""[\p{L}\p{N}]+""").findAll(value.lowercase().replace('ё', 'е')).joinToString(" ") { it.value }

internal fun receiptLines(document: ReceiptDocument): List<ReceiptLine> =
    document.lines.groupBy { listOf(receiptNameKey(it.name), it.unit, it.price, it.barcode) }.values.map { group ->
        // Group by original fiscal text first: different store article IDs must not collapse.
        group.first().copy(name = normalizedReceiptItemName(document.seller, group.first().name),
            amount = group.fold(BigDecimal.ZERO) { acc, row -> acc + row.amount }, sum = group.sumOf { it.sum })
    }

internal data class ReceiptCandidate(val key: String, val events: List<PurchaseEvent>, val codes: Set<String>) {
    val name get() = events.first().name
    val weighted get() = events.first().weightGrams != null
    val quantity get() = events.sumOf { it.quantity }
    val grams get() = events.sumOf { it.weightGrams ?: 0 }
    val sum: Long? get() {
        if (events.any { it.unitPrice == null }) return null
        val totals = events.map { event ->
            if (event.weightGrams != null) priceForWeight(event.unitPrice!!, event.weightGrams)
            else runCatching { Math.multiplyExact(event.unitPrice!!, event.quantity.toLong()) }.getOrNull()
        }
        return if (totals.any { it == null }) null else runCatching {
            totals.filterNotNull().fold(0L) { total, amount -> Math.addExact(total, amount) }
        }.getOrNull()
    }
}

internal fun receiptCandidates(archive: ArchivedList, codes: Map<String, Set<String>> = emptyMap(),
    excludedIds: Set<String> = emptySet(), linkedGroups: Map<String, String> = emptyMap(), storeId: String? = null, separateUnlinked: Boolean = false): List<ReceiptCandidate> {
    fun productKey(event: PurchaseEvent): String = when {
        event.customProductId.isNotBlank() -> "custom:" + event.customProductId
        event.productId != null -> "lenta:" + event.productId
        else -> "name:" + receiptNameKey(event.name)
    }
    val decoded = archive.events.mapNotNull(::decodePurchaseEvent)
    val counts = decoded.groupingBy { it.id }.eachCount()
    return decoded
        .filter { event -> event.id.isNotBlank() && counts[event.id] == 1 && event.id !in excludedIds && (storeId == null || event.storeId == storeId ||
            (event.storeId.isBlank() && (event.productId == null || storeId == lentaStoreId()))) }
        .groupBy { Triple(linkedGroups[it.id] ?: if (it.priceType == "receipt" || separateUnlinked) "receipt:" + it.id else productKey(it), it.weightGrams != null, it.storeId) }
        .map { (_, events) ->
            ReceiptCandidate(events.map { it.id }.sorted().joinToString("|"), events, codes[productKey(events.first())] ?: emptySet())
        }
}

private fun receiptTokens(name: String): Set<String> = receiptNameKey(name).split(" ")
    .filter { it.length >= 3 && it.any(Char::isLetter) && it !in setOf("россия", "товар", "упак", "штук", "штучный") }.toSet()

private fun receiptFamily(name: String): String? {
    val tokens = receiptTokens(name)
    return when {
        tokens.any { it == "sheba" || it.startsWith("шеба") || it.startsWith("корм") || it.startsWith("пауч") } -> "petfood"
        tokens.any { it.startsWith("кофе") } -> "coffee"
        tokens.any { it.startsWith("кревет") } -> "shrimp"
        tokens.any { it.startsWith("чиабат") } -> "ciabatta"
        tokens.any { it.startsWith("лаваш") } -> "lavash"
        else -> null
    }
}

private fun receiptCompatible(line: ReceiptLine, candidate: ReceiptCandidate): Boolean =
    line.unit == -1 || (line.supported && line.weighted == candidate.weighted)

private fun sharedReceiptTokens(line: ReceiptLine, candidate: ReceiptCandidate): Int {
    val a = receiptTokens(line.name); val b = receiptTokens(candidate.name)
    return a.count { x -> b.any { y -> x == y || (minOf(x.length, y.length) >= 4 && (x.startsWith(y) || y.startsWith(x))) } }
}

private fun sameReceiptAmount(line: ReceiptLine, candidate: ReceiptCandidate): Boolean {
    val resolved = line.forCandidate(candidate)
    return if (candidate.weighted) resolved.grams == candidate.grams else resolved.quantity == candidate.quantity
}

/** Приоритет штрихкода; сходство названий никогда не подменяет выбор вкуса корма. */
internal fun suggestedReceiptMatches(lines: List<ReceiptLine>, candidates: List<ReceiptCandidate>,
    confirmed: Map<Int, String> = emptyMap()): Map<Int, String> {
    val result = confirmed.filter { (index, key) -> index in lines.indices &&
        (key.isEmpty() || candidates.any { it.key == key }) }.toMutableMap()
    fun pass(options: (Int, ReceiptLine, List<ReceiptCandidate>) -> List<ReceiptCandidate>) {
        val free = candidates.filter { it.key !in result.values }
        val proposed = lines.mapIndexedNotNull { i, line ->
            if (i in result) null else options(i, line, free.filter { receiptCompatible(line, it) })
                .singleOrNull()?.let { i to it.key }
        }
        proposed.filter { pair -> proposed.count { it.second == pair.second } == 1 }
            .forEach { result[it.first] = it.second }
    }
    pass { _, line, free -> if (line.barcode.isBlank()) emptyList() else free.filter {
        it.codes.any { code -> barcodeMatches(code, line.barcode) }
    } }
    fun ambiguousPet(line: ReceiptLine): Boolean = receiptFamily(line.name) == "petfood" &&
        (lines.count { receiptFamily(it.name) == "petfood" } > 1 ||
            candidates.count { receiptFamily(it.name) == "petfood" } > 1)
    pass { _, line, free -> if (line.barcode.isNotBlank() || ambiguousPet(line)) emptyList() else
        free.filter { receiptNameKey(it.name) == receiptNameKey(line.name) } }
    // Ошибочная единица продажи не означает, что товар отсутствует. Только точная идентичность.
    val freeAll = candidates.filter { it.key !in result.values }
    val wrongUnits = lines.mapIndexedNotNull { i, line ->
        if (i in result || !line.supported || ambiguousPet(line)) null else freeAll.filter { candidate ->
            candidate.events.size == 1 && candidate.weighted != line.weighted &&
                (if (line.barcode.isNotBlank()) candidate.codes.any { barcodeMatches(it, line.barcode) }
                 else receiptNameKey(candidate.name) == receiptNameKey(line.name))
        }.singleOrNull()?.let { i to it.key }
    }
    wrongUnits.filter { pair -> wrongUnits.count { it.second == pair.second } == 1 }.forEach { result[it.first] = it.second }
    pass { _, line, free ->
        if (line.barcode.isNotBlank() || ambiguousPet(line)) emptyList() else {
            val family = receiptFamily(line.name)
            val related = free.filter { candidate ->
                val other = receiptFamily(candidate.name)
                (family != null && family == other && lines.count { receiptFamily(it.name) == family } == 1 &&
                    candidates.count { receiptFamily(it.name) == family } == 1) ||
                    (sharedReceiptTokens(line, candidate) >= 2 && (family == null || family == other))
            }
            // Не связываем неоднозначные названия только на основании одинаковой цены.
            if (related.size == 1) related.filter { sameReceiptAmount(line, it) ||
                sharedReceiptTokens(line, it) >= 2 } else emptyList()
        }
    }
    return result
}

internal fun receiptMatchRank(line: ReceiptLine, candidate: ReceiptCandidate): Int {
    if (line.barcode.isNotBlank() && candidate.codes.any { barcodeMatches(it, line.barcode) }) return 0
    if (receiptNameKey(line.name) == receiptNameKey(candidate.name)) return 1
    return 100 - 8 * sharedReceiptTokens(line, candidate).coerceAtMost(10) -
        (if (sameReceiptAmount(line, candidate)) 4 else 0) -
        (if (line.sum == candidate.sum) 2 else 0)
}

internal fun receiptEntryId(document: ReceiptDocument, index: Int): String =
    java.util.UUID.nameUUIDFromBytes(("receipt:" + document.key + ":" + index).toByteArray(Charsets.UTF_8)).toString()

internal data class ReceiptChange(val eventId: String, val price: Long, val quantity: Int?, val grams: Int?, val replaceUnit: Boolean = false)
internal data class ReceiptComparison(val candidate: ReceiptCandidate?, val changes: List<ReceiptChange>?, val differs: Boolean, val issue: String?)

internal fun canSplitReceiptLine(raw: ReceiptLine, candidate: ReceiptCandidate?): Boolean {
    if (candidate == null || candidate.events.size != 1) return false
    val line = raw.forCandidate(candidate)
    return line.supported && line.weighted == candidate.weighted && line.computedTotal() == line.sum &&
        if (line.weighted) (line.grams ?: 0) in 1 until candidate.grams else (line.quantity ?: 0) in 1 until candidate.quantity
}

internal fun compareMultiReceiptLine(raw: ReceiptLine, candidate: ReceiptCandidate?, multiple: Boolean): ReceiptComparison {
    if (canSplitReceiptLine(raw, candidate)) return ReceiptComparison(candidate, null, true, "Часть покупки относится к этому чеку. Выделите нужное количество или вес.")
    if (multiple && candidate != null) {
        val line = raw.forCandidate(candidate)
        if (line.weighted == candidate.weighted && (if (line.weighted) (line.grams ?: 0) < candidate.grams else (line.quantity ?: 0) < candidate.quantity))
            return ReceiptComparison(candidate, null, true, "Разделите покупки вручную, чтобы не уменьшить сумму другого чека")
    }
    return compareReceiptLine(raw, candidate)
}

internal fun compareReceiptLine(raw: ReceiptLine, candidate: ReceiptCandidate?): ReceiptComparison {
    val line = candidate?.let { raw.forCandidate(it) } ?: raw
    if (!line.supported) return ReceiptComparison(candidate, null, true, "Единица измерения не поддерживается")
    if (candidate == null) return ReceiptComparison(null, null, true, "Нет соответствия в архиве")
    if (line.weighted != candidate.weighted) {
        if (candidate.events.size != 1 || line.computedTotal() != line.sum) return ReceiptComparison(candidate, null, true, "Разные единицы продажи — уточните покупку")
        return ReceiptComparison(candidate, listOf(ReceiptChange(candidate.events.single().id, line.price,
            if (line.weighted) 1 else line.quantity, line.grams, replaceUnit = true)), true, "Исправить единицу продажи")
    }
    val differentAmount = if (line.weighted) line.grams != candidate.grams else line.quantity != candidate.quantity
    // Кассовое округление отдельных строк может отличаться от округления объединённой строки.
    if (!differentAmount && candidate.sum == line.sum) return ReceiptComparison(candidate, emptyList(), false, null)
    if (line.computedTotal() != line.sum) return ReceiptComparison(candidate, null, true, "Цена, вес или сумма в чеке не согласуются — проверьте исходные данные")
    val differs = true
    val quantities = candidate.events.map { it.quantity }.toMutableList()
    if (candidate.events.size > 1 && differentAmount) {
        if (line.weighted) return ReceiptComparison(candidate, null, differs, "Несколько весовых покупок — уточните вес каждой")
        val target = line.quantity ?: return ReceiptComparison(candidate, null, differs, "Некорректное количество")
        if (target < quantities.size) return ReceiptComparison(candidate, null, differs, "Для уменьшения количества нужно удалить лишнюю покупку вручную")
        var delta = target - quantities.sum()
        for (i in quantities.indices.reversed()) {
            val adjustment = delta.coerceIn(1 - quantities[i], 999 - quantities[i])
            quantities[i] += adjustment
            delta -= adjustment
        }
        if (delta != 0) return ReceiptComparison(candidate, null, differs, "Не удалось распределить количество")
    }
    val changes = candidate.events.mapIndexed { index, event ->
        ReceiptChange(event.id, line.price,
            if (line.weighted) null else if (candidate.events.size == 1) line.quantity else quantities[index],
            if (!line.weighted) null else if (candidate.events.size == 1) line.grams else event.weightGrams)
    }
    val calculated = changes.map { change ->
        if (change.grams != null) priceForWeight(change.price, change.grams)
        else change.quantity?.let { runCatching { Math.multiplyExact(change.price, it.toLong()) }.getOrNull() }
    }
    if (calculated.any { it == null } || calculated.filterNotNull().sum() != line.sum)
        return ReceiptComparison(candidate, null, differs, "Сумма отдельных покупок не совпадает с чеком")
    return ReceiptComparison(candidate, changes, differs, null)
}
