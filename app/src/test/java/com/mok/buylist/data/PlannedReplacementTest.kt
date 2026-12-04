package com.mok.buylist.data

import org.junit.Assert.*
import org.junit.Test

class PlannedReplacementTest {
    @Test fun replacementUsesNewIdentityAndPreservesCompatibleQuantity() {
        val old = ShoppingItem(name = "Йогурт", nameKey = "custom:a", customProductId = "a", quantity = 3)
        val next = plannedReplacement(old, "lenta:42", "Другой йогурт", false, "shop", 100, "buyer")
        assertNotEquals(old.id, next.id)
        assertEquals(42L, next.productId)
        assertEquals("", next.customProductId)
        assertEquals(3, next.quantity)
        assertEquals("shop", next.plannedStoreId)
        assertEquals("", next.purchaseEvent)
    }

    @Test fun changingUnitNeverTreatsPiecesAsKilograms() {
        val old = ShoppingItem(name = "Товар", nameKey = "custom:a", customProductId = "a", quantity = 3)
        val next = plannedReplacement(old, "custom:b", "Весовой", true, "", 100, "buyer")
        assertEquals(1, next.quantity)
        assertEquals(1000, next.weightGrams)
        val third = plannedReplacement(next.copy(weightGrams = 750), "custom:c", "Другой весовой", true, "", 101, "buyer")
        assertEquals(750, third.weightGrams)
        val fourth = plannedReplacement(third, "custom:d", "Штучный", false, "", 102, "buyer")
        assertNull(fourth.weightGrams)
        assertEquals(1, fourth.quantity)
    }
}
