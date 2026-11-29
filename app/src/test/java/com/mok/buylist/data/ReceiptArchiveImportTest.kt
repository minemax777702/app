package com.mok.buylist.data

import java.math.BigDecimal
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class ReceiptArchiveImportTest {
    private val receipt = ReceiptDocument("1234567890123456", "123", "456", "2026-11-29T17:07:00", "Красное и Белое", 50684,
        listOf(ReceiptLine("Креветки", 11, BigDecimal("0.832"), 48900, 40685),
            ReceiptLine("Кофе", -1, BigDecimal.ONE, 9999, 9999)))

    @Test fun usesFiscalIdentityAndExplicitUnits() {
        assertEquals(receiptArchiveUid(receipt), receiptArchiveUid(receipt.copy(seller = "КБ")))
        assertNotEquals(receiptArchiveUid(receipt), receiptArchiveUid(receipt.copy(fd = "124")))
        assertNotNull(receiptDateMillis(receipt.date, ZoneId.of("Europe/Moscow")))
        assertNull(receiptDateMillis(""))
        assertTrue(runCatching { resolvedReceiptImportLines(receipt, emptyMap()) }.isFailure)
        val lines = resolvedReceiptImportLines(receipt, mapOf(1 to 0))
        assertEquals(50684L, lines.sumOf { it.sum })
        assertEquals(832, lines.first().grams)
        assertEquals(1, lines.last().quantity)
        assertNotEquals(receiptEntryId(receipt, 0), receiptEntryId(receipt, 1))
    }
}
