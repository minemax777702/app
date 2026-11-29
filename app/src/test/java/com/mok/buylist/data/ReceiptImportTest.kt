package com.mok.buylist.data

import org.junit.Assert.*
import org.junit.Test

class ReceiptImportTest {
    private val json = """{"data":{"json":{"fiscalDriveNumber":"123","fiscalDocumentNumber":456,"fiscalSign":789,
        "operationType":1,"totalSum":47315,"user":"Лента","items":[
        {"name":"Креветки","itemsQuantityMeasure":11,"quantity":0.832,"price":48900,"sum":40685},
        {"name":"SHEBA говядина 75г","itemsQuantityMeasure":0,"quantity":1,"price":3315,"sum":3315},
        {"name":"SHEBA говядина 75г","itemsQuantityMeasure":0,"quantity":1,"price":3315,"sum":3315}]}}}"""

    @Test fun parsesFiscalJsonAndGroupsOnlyEqualPrices() {
        val receipt = parseReceiptJson(json)
        assertEquals("123:456:789", receipt.key)
        assertEquals(47315L, receipt.total)
        assertEquals(2, receiptLines(receipt).size)
        assertEquals(832, receiptLines(receipt).first().grams)
        assertEquals(2, receiptLines(receipt).last().quantity)
        assertEquals(receipt, parseReceiptJson(receipt.sanitizedJson()))
    }

    @Test fun uniqueCoffeeAndReceiptRounding() {
        val event = checkNotNull(decodePurchaseEvent(purchaseEvent(ShoppingItem(name = "Кофе растворимый JACOBS", productId = 10L), null, 1L, "buyer", 39999L)))
        val candidate = ReceiptCandidate("coffee", listOf(event), emptySet())
        val line = ReceiptLine("КОФЕ JACOBS 95г", 0, java.math.BigDecimal.ONE, 39999L, 39999L)
        assertEquals("coffee", suggestedReceiptMatches(listOf(line), listOf(candidate))[0])
        assertFalse(compareReceiptLine(line.copy(unit = -1), candidate).differs)
        val shrimp = checkNotNull(decodePurchaseEvent(purchaseEvent(ShoppingItem(name = "Креветки", weightGrams = 832), null, 1L, "buyer", 74999L)))
        val row = receiptLines(parseReceiptJson(json)).first()
        val change = compareReceiptLine(row, ReceiptCandidate("shrimp", listOf(shrimp), emptySet())).changes!!.single()
        assertEquals(48900L, change.price)
        assertEquals(832, change.grams)
        val corrected = shrimp.copy(unitPrice = change.price, weightGrams = change.grams)
        assertFalse(compareReceiptLine(row, ReceiptCandidate("shrimp", listOf(corrected), emptySet())).differs)
    }

    @Test fun keepsImportedLinesSeparateAndCorrectsGroupedPieceQuantity() {
        val a = checkNotNull(decodePurchaseEvent(purchaseEvent(ShoppingItem(name = "Кофе", productId = 10L), null, 1L, "buyer", 10000L)))
        val b = a.copy(id = "second")
        val group = ReceiptCandidate("group", listOf(a, b), emptySet())
        val line = ReceiptLine("Кофе", 0, java.math.BigDecimal("3"), 9000L, 27000L)
        val result = compareReceiptLine(line, group)
        assertEquals(3, result.changes!!.sumOf { it.quantity ?: 0 })
        val archive = ArchivedList(completedAt = 1L, itemCount = 2, items = "Кофе\nКофе",
            purchaseEvents = listOf(a.copy(priceType = "receipt"), b.copy(priceType = "receipt")).joinToString("\n", transform = ::encodePurchaseEvent))
        assertEquals(2, receiptCandidates(archive).size)
        assertEquals(2, receiptCandidates(archive.copy(purchaseEvents = listOf(a, b).joinToString("\n", transform = ::encodePurchaseEvent))).single().quantity)
    }

    @Test fun checksTotalAndDoesNotTreatReturnsAsPurchases() {
        assertTrue(runCatching { parseReceiptJson(json.replace("47315", "1")) }.isFailure)
        assertTrue(runCatching { parseReceiptJson(json.replace("\"operationType\":1", "\"operationType\":2")) }.isFailure)
    }

    @Test fun confirmsExactMatchesAndOffersCorrectedQuantityAndPrice() {
        val receipt = parseReceiptJson(json)
        val shrimp = purchaseEvent(ShoppingItem(name = "Креветки", productId = 1L, weightGrams = 832), null, 1L, "buyer", 74999L)
        val beef = purchaseEvent(ShoppingItem(name = "SHEBA говядина 75г", productId = 2L), null, 1L, "buyer", 3499L)
        val salmon = purchaseEvent(ShoppingItem(name = "SHEBA лосось 75г", productId = 3L), null, 1L, "buyer", 3499L)
        val archive = ArchivedList(completedAt = 1L, itemCount = 3, items = "Креветки\nSHEBA говядина 75г\nSHEBA лосось 75г",
            purchaseEvents = listOf(shrimp, beef, salmon).joinToString("\n"))
        val candidates = receiptCandidates(archive)
        val lines = receiptLines(receipt)
        val matches = suggestedReceiptMatches(lines, candidates)
        assertEquals(1, matches.size)
        assertFalse(matches.containsKey(1)) // несколько вкусов: только ручной выбор
        val beefKey = candidates.single { it.name.contains("говядина") }.key
        val confirmed = suggestedReceiptMatches(lines, candidates, mapOf(1 to beefKey))
        val corrected = compareReceiptLine(lines[1], candidates.single { it.key == confirmed[1] })
        assertTrue(corrected.differs)
        assertEquals(2, corrected.changes!!.single().quantity)
        assertEquals(3315L, corrected.changes.single().price)
        assertNull(compareReceiptLine(lines[1], null).changes)
        assertFalse(suggestedReceiptMatches(listOf(lines[1].copy(name = "SHEBA 75г")), candidates).containsKey(0))
        assertNull(compareReceiptLine(lines[1].copy(sum = 1), candidates.single { it.key == beefKey }).changes)
    }
}
