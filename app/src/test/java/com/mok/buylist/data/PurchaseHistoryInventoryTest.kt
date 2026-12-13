package com.mok.buylist.data

import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal
import java.math.BigInteger

class PurchaseHistoryInventoryTest {
    private val event = PurchaseEvent("event", 7, "Молоко", 100, "receipt", 2, 100,
        "", "", "", 0, storeId = "store")
    private val archive = ArchivedList(completedAt = 100, itemCount = 1, items = event.name,
        uid = "archive", quantities = "2", purchaseEvents = encodePurchaseEvent(event))
    private val document = ReceiptDocument("123", "456", "789", "2026-12-01T10:00:00", "Магнит", 200,
        listOf(ReceiptLine("Молоко", 0, BigDecimal("2"), 100, 200)))
    private val receipt = StoredReceipt(document.key, archive.uid, "store", document.sanitizedJson(), 100)
    private val link = StoredReceiptLink(receipt.key, 0, event.id, 100)

    @Test fun exactAmountsAndFiscalHashRemainStable() {
        val first = purchaseHistoryInventory(listOf(archive), listOf(receipt), listOf(link))
        assertTrue(first.issues.toString(), first.issues.isEmpty())
        assertEquals(BigInteger.valueOf(200), first.paidKopecks)
        assertEquals(BigInteger.valueOf(200), first.paidByStore["store"])
        assertEquals(64, first.receiptDigests.getValue(receipt.key).length)
        assertEquals(first, purchaseHistoryInventory(listOf(archive), listOf(receipt), listOf(link)))
    }

    @Test fun catchesDuplicateAndTrailingEventsRatherThanTruncatingThem() {
        val broken = archive.copy(purchaseEvents = archive.purchaseEvents + "\n" + archive.purchaseEvents)
        val inventory = purchaseHistoryInventory(listOf(broken), listOf(receipt), listOf(link))
        assertTrue("archive:archive:event-count" in inventory.issues)
        assertTrue("purchase:event:duplicate-event-id" in inventory.issues)
        assertTrue("link:${receipt.key}:0:missing-or-foreign-purchase" in inventory.issues)
        assertEquals(2, inventory.purchases.size)
    }

    @Test fun duplicateReceiptLinksAndMissingReceiptsAreReported() {
        val missing = StoredReceiptLink("missing", 0, event.id, 100)
        val inventory = purchaseHistoryInventory(listOf(archive), listOf(receipt, receipt),
            listOf(link, link, missing))
        assertTrue("receipt:${receipt.key}:duplicate-key" in inventory.issues)
        assertTrue("link:${receipt.key}:0:duplicate-row" in inventory.issues)
        assertTrue("link:missing:0:missing-receipt" in inventory.issues)
    }

    @Test fun changedPaidAmountIsDetectedWithoutChangingFiscalPayload() {
        val changed = archive.copy(purchaseEvents = encodePurchaseEvent(event.copy(unitPrice = 120)))
        val inventory = purchaseHistoryInventory(listOf(changed), listOf(receipt), listOf(link))
        assertEquals(BigInteger.valueOf(240), inventory.paidKopecks)
        assertTrue("link:${receipt.key}:0:amount-mismatch" in inventory.issues)
        assertEquals(receipt.json, document.sanitizedJson())
    }
}
