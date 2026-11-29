package com.mok.buylist.data

import com.mok.buylist.sync.barcodeMatches
import kotlinx.serialization.json.*
import java.math.BigDecimal

internal data class ReceiptLine(val name: String, val unit: Int, val amount: BigDecimal,
    val price: Long, val sum: Long, val barcode: String = "") {
    val weighted get() = unit == 11
    val supported get() = unit == 0 || unit == 11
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
        group.first().copy(amount = group.fold(BigDecimal.ZERO) { acc, row -> acc + row.amount }, sum = group.sumOf { it.sum })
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
        return if (totals.any { it == null }) null else totals.filterNotNull().sum()
    }
}

internal fun receiptCandidates(archive: ArchivedList, codes: Map<String, Set<String>> = emptyMap()): List<ReceiptCandidate> {
    fun productKey(event: PurchaseEvent): String = when {
        event.customProductId.isNotBlank() -> "custom:" + event.customProductId
        event.productId != null -> "lenta:" + event.productId
        else -> "name:" + receiptNameKey(event.name)
    }
    return archive.events.mapNotNull(::decodePurchaseEvent)
        .groupBy { Triple(productKey(it), it.weightGrams != null, it.storeId) }
        .map { (group, events) ->
            ReceiptCandidate(events.map { it.id }.sorted().joinToString("|"), events, codes[group.first] ?: emptySet())
        }
}

internal fun suggestedReceiptMatches(lines: List<ReceiptLine>, candidates: List<ReceiptCandidate>): Map<Int, String> {
    val proposed = lines.mapIndexedNotNull { index, line ->
        if (!line.supported) return@mapIndexedNotNull null
        val compatible = candidates.filter { it.weighted == line.weighted }
        val exact = if (line.barcode.isNotEmpty()) compatible.filter { candidate ->
            candidate.codes.any { barcodeMatches(it, line.barcode) }
        } else compatible.filter { receiptNameKey(it.name) == receiptNameKey(line.name) }
        exact.singleOrNull()?.let { index to it.key }
    }
    return proposed.filter { pair -> proposed.count { it.second == pair.second } == 1 }.toMap()
}

internal fun receiptMatchRank(line: ReceiptLine, candidate: ReceiptCandidate): Int {
    if (line.barcode.isNotBlank() && candidate.codes.any { barcodeMatches(it, line.barcode) }) return 0
    if (receiptNameKey(line.name) == receiptNameKey(candidate.name)) return 1
    val a = receiptNameKey(line.name).split(" ").filter { it.length >= 3 }.toSet()
    val b = receiptNameKey(candidate.name).split(" ").filter { it.length >= 3 }.toSet()
    return 100 - a.count { token -> b.any { it == token || (minOf(it.length, token.length) >= 4 && (it.startsWith(token) || token.startsWith(it))) } }
}

internal data class ReceiptChange(val eventId: String, val price: Long, val quantity: Int?, val grams: Int?)
internal data class ReceiptComparison(val candidate: ReceiptCandidate?, val changes: List<ReceiptChange>?, val differs: Boolean, val issue: String?)

internal fun compareReceiptLine(line: ReceiptLine, candidate: ReceiptCandidate?): ReceiptComparison {
    if (!line.supported) return ReceiptComparison(candidate, null, true, "Единица измерения не поддерживается")
    if (candidate == null) return ReceiptComparison(null, null, true, "Нет соответствия в архиве")
    if (line.weighted != candidate.weighted) return ReceiptComparison(candidate, null, true, "Разные единицы продажи")
    if (line.computedTotal() != line.sum) return ReceiptComparison(candidate, null, true, "Сумма не воспроизводится по цене и количеству")
    val differentAmount = if (line.weighted) line.grams != candidate.grams else line.quantity != candidate.quantity
    val differs = differentAmount || candidate.events.any { it.unitPrice != line.price } || candidate.sum != line.sum
    if (candidate.events.size > 1 && differentAmount)
        return ReceiptComparison(candidate, null, differs, "Несколько покупок с разным общим количеством — исправьте вручную")
    val changes = candidate.events.map { event ->
        ReceiptChange(event.id, line.price,
            if (line.weighted) null else if (candidate.events.size == 1) line.quantity else event.quantity,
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
