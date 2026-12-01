package com.mok.buylist.data

import java.math.BigDecimal
import org.junit.Assert.*
import org.junit.Test

class ReceiptNormalizationTest {
    private val seller = "ОБЩЕСТВО С ОГРАНИЧЕННОЙ ОТВЕТСТВЕННОСТЬЮ \"АЛЬФА-М\""

    @Test fun knownSellerUsesActiveBrandOnly() {
        val deleted = ShoppingStore("old", "Красное & Белое", updatedAt = 1, deleted = true)
        val active = ShoppingStore("new", "КБ", updatedAt = 2)
        assertEquals("Красное & Белое", receiptStoreBrand(seller))
        assertEquals(active, resolveReceiptStore(seller, listOf(deleted, active)))
        assertNull(resolveReceiptStore(seller, listOf(deleted)))
        assertNull(receiptStoreBrand("ООО Альфа-Маркет"))
    }

    @Test fun receiptStoreLabelIsCanonicalWithOrWithoutExistingStore() {
        val canonical = "Красное & Белое"
        for (alias in listOf(canonical, "Красное и Белое", "КБ", seller)) {
            val store = ShoppingStore("existing", alias, updatedAt = 1)
            assertEquals(canonical, receiptStoreDisplayName(alias, null))
            assertEquals(canonical, receiptStoreDisplayName(seller, store))
            assertEquals(canonical, receiptStoreDisplayName(store.name))
            assertEquals(alias, store.name)
            assertEquals("existing", store.id)
        }
        val other = ShoppingStore("other", "Магнит", updatedAt = 1)
        assertEquals("Магнит", receiptStoreDisplayName(seller, other))
        assertEquals("ООО Альфа-Маркет", receiptStoreDisplayName("ООО Альфа-Маркет", null))
    }

    @Test fun stripsConfirmedArticlesWithoutChangingRawReceiptOrMergingDistinctCodes() {
        val rows = listOf(ReceiptLine("7372 Пакет-майка", 0, BigDecimal.ONE, 499, 499),
            ReceiptLine("7373 Пакет-майка", 0, BigDecimal.ONE, 499, 499))
        val receipt = ReceiptDocument("1", "2", "3", "2026-11-29T17:21:00", seller, 998, rows)
        val normalized = receiptLines(receipt)
        assertEquals(2, normalized.size)
        assertEquals(listOf("Пакет-майка", "Пакет-майка"), normalized.map { it.name })
        assertEquals(998L, normalized.sumOf { it.sum })
        assertTrue(receipt.sanitizedJson().contains("7372 Пакет-майка"))
        assertEquals("31087 Пиво", normalizedReceiptItemName("Другой магазин", "31087 Пиво"))
        assertEquals("1000 г Сахар", normalizedReceiptItemName(seller, "1000 г Сахар"))
    }
}
