package com.mok.buylist.ui

import org.junit.Assert.*
import org.junit.Test

class ShoppingFamilyIntegrationTest {
    private fun purchase(id: String, key: String, price: Long, grams: Int? = null) =
        ExpensePurchase(id, key, key, "trip", "buyer", 100, 1, price, weightGrams = grams)

    @Test fun familyStatisticsPreserveEventsAndTotals() {
        val index = ShoppingFamilyIndex(mapOf("family:a" to setOf("custom:a", "lenta:2")),
            mapOf("family:a" to "Корм"), emptyList())
        val original = listOf(purchase("1", "custom:a", 1500), purchase("2", "lenta:2", 10000, 500),
            purchase("3", "custom:other", 1200))
        val projected = index.groupedPurchases(original)
        assertEquals(listOf("family:a", "family:a", "custom:other"), projected.map { it.productKey })
        assertEquals(original.map { it.id }, projected.map { it.id })
        assertEquals(expenseSum(original), expenseSum(projected))
        assertEquals(original.take(2), index.purchasesForFamily("family:a", original))
        assertEquals(2, frequentProducts(projected).size)
    }

    @Test fun barcodeSearchNeverExpandsToOtherVariants() {
        val rows = listOf("a", "b").map { id ->
            ProductSearchRow.custom(com.mok.buylist.data.CustomProduct(id, "Йогурт Бренд", updatedAt = 1))
        }
        val index = ShoppingFamilyIndex(mapOf("family:a" to setOf("custom:a", "custom:b")), emptyMap(), rows)
        assertEquals(1, index.matches("Йогурт").size)
        assertTrue(index.matches("4607078115610").isEmpty())
    }

    @Test fun ambiguousSharedIdentityIsNotAssignedToTwoFamilies() {
        val index = ShoppingFamilyIndex(mapOf("family:a" to setOf("a", "b"), "family:b" to setOf("c", "d")),
            emptyMap(), emptyList(), mapOf("a" to "same", "c" to "same"))
        assertNull(index.familyForProduct("same"))
    }
}
