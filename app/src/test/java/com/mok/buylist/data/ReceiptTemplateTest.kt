package com.mok.buylist.data

import com.mok.buylist.sync.*
import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal
import java.time.ZoneId

class ReceiptTemplateTest {
    @Test fun duplicateBakeryCanBeCorrectedAndRemovedAcrossSync() {
        val original = purchaseEvent(ShoppingItem(name = "Чиабатта", productId = 1L, weightGrams = 1000), null, 1L, "buyer", 7499L)
        val second = purchaseEvent(ShoppingItem(name = "Чиабатта", productId = 1L), null, 2L, "buyer", 7499L)
        val archive = ArchivedList(completedAt = 3L, itemCount = 2, items = "Чиабатта\nЧиабатта", purchaseEvents = "$original\n$second")
        assertEquals(14998L, archiveReceiptPrint(archive, emptyList(), ZoneId.of("UTC")).total)
        val line = ReceiptLine("Чиабатта", 0, BigDecimal.ONE, 7499, 7499)
        val candidate = receiptCandidates(archive).single { it.weighted }
        val change = compareReceiptLine(line, candidate).changes!!.single()
        assertTrue(change.replaceUnit)
        val amended = amendPurchaseEvent(original, change.price, "", 10L, change.quantity, change.grams, change.replaceUnit)!!
        assertNull(decodePurchaseEvent(amended)!!.weightGrams)
        val remote = SyncArchive(archive.uid, 3L, archive.names, archive.buyerIds, 0, 1, archive.counts, archive.events)
        val deletion = SyncTomb(TombKind.ARCHIVE, archivePurchaseDeletionKey(decodePurchaseEvent(original)!!.id), 11L)
        val merged = SyncMerge.merge(Snapshot(archives = listOf(remote)), Snapshot(tombs = listOf(deletion)))
        assertEquals(listOf(second), merged.archives.single().purchaseEvents)
        assertEquals(merged, SyncMerge.merge(merged, Snapshot(archives = listOf(remote))))
        val print = archiveReceiptPrint(archive.copy(items = "Чиабатта", itemCount = 1, purchaseEvents = second), emptyList(), ZoneId.of("UTC"))
        assertEquals(7499L, print.total)
        assertTrue(print.asText().contains("Чиабатта | 74,99 ₽/шт. | 1 шт. | 74,99 ₽"))
        assertEquals(1, print.rows.size)
        assertEquals(print.total, print.rows.single().total)
        assertEquals(0, print.unknown)
        assertTrue(print.asText().endsWith("Итого: 74,99 ₽"))
    }
}
