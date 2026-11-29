package com.mok.buylist.data

import com.mok.buylist.sync.*
import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal

class MultiReceiptTest {
    @Test fun sharedPurchaseCannotBeClaimedTwiceAndQuantityIsNotLost() {
        val a = ReceiptDocument("1","2","3","2026-11-29T17:07","Лента",200,
            listOf(ReceiptLine("Кофе",0,BigDecimal("2"),100,200)))
        val b = a.copy(fd = "4")
        val rowA = StoredReceipt(a.key,"archive","lenta",a.sanitizedJson(),1)
        val rowB = StoredReceipt(b.key,"archive","lenta",b.sanitizedJson(),2)
        val original = checkNotNull(decodePurchaseEvent(purchaseEvent(ShoppingItem(name = "Кофе", quantity = 4), null, 1L, "buyer", 100L)))
        val candidate = ReceiptCandidate(original.id,listOf(original),emptySet())
        assertTrue(canSplitReceiptLine(a.lines.single(),candidate))
        assertNull(compareMultiReceiptLine(a.lines.single(),candidate,true).changes)
        val older = StoredReceiptLink(a.key,0,original.id,3)
        val newer = StoredReceiptLink(b.key,0,original.id,4)
        assertEquals(listOf(newer),effectiveReceiptLinks(listOf(rowA,rowB),listOf(older,newer)))
        // A detached receipt no longer reserves a purchase. An imported fiscal
        // event always belongs to its original receipt, even after a concurrent link.
        assertEquals(listOf(older), effectiveReceiptLinks(listOf(rowA, rowB.copy(deleted = true)), listOf(older, newer)))
        val fiscalId = receiptEntryId(a, 0)
        val own = older.copy(eventIds = fiscalId)
        val foreign = newer.copy(eventIds = fiscalId)
        assertEquals(listOf(own), effectiveReceiptLinks(listOf(rowA, rowB), listOf(own, foreign)))

    }

    @Test fun independentReceiptsAndLinksSurviveMergeAndBackup() {
        val a = ReceiptDocument("1","2","3","2026-11-29T17:07","Лента",100,
            listOf(ReceiptLine("Кофе",0,BigDecimal.ONE,100,100)))
        val b = a.copy(fd = "4", seller = "КБ")
        val rowA = StoredReceipt(a.key,"archive","lenta",a.sanitizedJson(),1)
        val rowB = StoredReceipt(b.key,"archive","kb",b.sanitizedJson(),2)
        val linkA = StoredReceiptLink(a.key,0,"a",3)
        val linkB = StoredReceiptLink(b.key,0,"b",4)
        val merged = SyncMerge.merge(Snapshot(receipts=listOf(rowA),receiptLinks=listOf(linkA)),
            Snapshot(receipts=listOf(rowB),receiptLinks=listOf(linkB)))
        assertEquals(2,merged.receipts.size)
        assertEquals(2,merged.receiptLinks.size)
        assertEquals(merged, SyncCodec.decode(SyncCodec.encode(merged)))
        assertEquals(merged, BackupCodec.decode(BackupCodec.encode(BackupContents("u", "Тест", merged))).snapshot)
        assertTrue(SyncCodec.decode(SyncCodec.encode(Snapshot())).receipts.isEmpty())
        assertTrue(merged.selectSection(SnapshotSection.LIST).receipts.isEmpty())
        assertEquals(merged.receipts, merged.selectSection(SnapshotSection.ARCHIVE).receipts)
        assertEquals(merged, SyncMerge.merge(merged, merged))
        val detached = SyncMerge.merge(merged, Snapshot(receipts=listOf(rowA.copy(deleted=true,updatedAt=5))))
        assertTrue(detached.receipts.single { it.key == a.key }.deleted)
    }
}
