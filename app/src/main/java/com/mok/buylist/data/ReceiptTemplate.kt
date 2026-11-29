package com.mok.buylist.data

import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class ReceiptPrintRow(val name: String, val unitPrice: Long?, val amount: String, val unit: String, val total: Long?)
internal data class ReceiptPrint(val store: String, val date: String, val rows: List<ReceiptPrintRow>, val total: Long, val unknown: Int = 0) {
    fun asText(): String = buildString {
        appendLine(store); appendLine(date); appendLine()
        appendLine("Продукт | Цена за ед. | Кол-во | Сумма")
        rows.forEach { row -> appendLine("${row.name} | ${row.unitPrice?.let { receiptMoney(it) + row.unit } ?: "—"} | ${row.amount} | ${row.total?.let(::receiptMoney) ?: "—"}") }
        appendLine(); append("Итого: ${receiptMoney(total)}")
        if (unknown > 0) append(" · без цены: $unknown")
    }
}
internal fun receiptMoney(kopecks: Long): String = BigDecimal.valueOf(kopecks, 2).toPlainString().replace('.', ',') + " ₽"
private fun receiptAmount(value: BigDecimal): String = value.stripTrailingZeros().toPlainString().replace('.', ',')
internal fun archiveReceiptPrint(archive: ArchivedList, stores: List<ShoppingStore>, zone: ZoneId = ZoneId.systemDefault()): ReceiptPrint {
    val events = archive.events.map(::decodePurchaseEvent)
    val shops = events.mapNotNull { purchaseStoreName(it, stores) }.distinct().joinToString(" / ").ifBlank { "Магазин не указан" }
    val rows = archive.names.mapIndexed { index, name ->
        val event = events[index]
        val quantity = event?.quantity ?: archive.counts[index]
        val grams = event?.weightGrams
        val price = event?.unitPrice
        val sum = price?.let { if (grams != null) priceForWeight(it, grams) else runCatching { Math.multiplyExact(it, quantity.toLong()) }.getOrNull() }
        ReceiptPrintRow(name, price, if (grams != null) receiptAmount(BigDecimal.valueOf(grams.toLong(), 3)) + " кг" else "$quantity шт.",
            if (grams != null) "/кг" else "/шт.", sum)
    }
    val total = archivedPurchaseTotal(archive)
    return ReceiptPrint(shops, DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm", Locale.ROOT).withZone(zone).format(Instant.ofEpochMilli(archive.completedAt)) + " · завершение списка",
        rows, total.kopecks, total.unknown)
}
internal fun fiscalReceiptPrint(receipt: ReceiptDocument): ReceiptPrint = ReceiptPrint(receipt.seller.ifBlank { "Магазин не указан" },
    receipt.date.replace('T', ' '), receipt.lines.map { row ->
        val suffix = when(row.unit) { 0 -> " шт."; 11 -> " кг"; else -> " ед." }
        ReceiptPrintRow(row.name, row.price, receiptAmount(row.amount) + suffix, when(row.unit) { 0 -> "/шт."; 11 -> "/кг"; else -> "" }, row.sum)
    }, receipt.total)
