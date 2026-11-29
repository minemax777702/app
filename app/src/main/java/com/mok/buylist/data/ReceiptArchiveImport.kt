package com.mok.buylist.data

import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

internal fun receiptArchiveUid(receipt: ReceiptDocument): String =
    UUID.nameUUIDFromBytes(("fiscal-archive:" + receipt.key).toByteArray(Charsets.UTF_8)).toString().replace("-", "")

internal fun receiptDateMillis(date: String, zone: ZoneId = ZoneId.systemDefault()): Long? {
    val value = date.trim()
    val result = runCatching { Instant.parse(value).toEpochMilli() }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(value).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { LocalDateTime.parse(value.replace(' ', 'T')).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { LocalDateTime.parse(value, DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss")).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { LocalDateTime.parse(value, DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
        ?: value.toLongOrNull()?.let { if (it in 1_000_000_000L..9_999_999_999L) it * 1000 else it }
    return result?.takeIf { it in 946684800000L..4102444800000L }
}

/** The original receipt is retained; unknown measures are explicitly chosen before import. */
internal fun resolvedReceiptImportLines(receipt: ReceiptDocument, units: Map<Int, Int>): List<ReceiptLine> {
    val lines = receiptLines(receipt).mapIndexed { index, raw ->
        val line = if (raw.unit == -1) raw.copy(unit = units[index] ?: -1) else raw
        require(line.supported && line.computedTotal() == line.sum) {
            "Проверьте единицу продажи и сумму: ${line.name}"
        }
        line
    }
    require(lines.sumOf { it.sum } == receipt.total) { "Итог не совпадает с чеком" }
    return lines
}

internal data class ReceiptArchiveResult(val uid: String, val warning: String? = null)
