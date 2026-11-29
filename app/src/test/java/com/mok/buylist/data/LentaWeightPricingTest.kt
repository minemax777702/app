package com.mok.buylist.data

import org.junit.Assert.*
import org.junit.Test

class LentaWeightPricingTest {
    @Test fun usesPreciseKgPriceInsteadOfRoundedQuantum() {
        assertEquals("189.99", lentaCatalogPrice("95", "189.99", true, 500))
        assertEquals(1900L, priceForWeight(18999, 100))
        assertEquals(9500L, priceForWeight(18999, 500))
        assertEquals(14249L, priceForWeight(18999, 750))
    }

    @Test fun fallbackUsesKnownBaseOnly() {
        assertEquals("190.00", lentaCatalogPrice("95", "", true, 500))
        assertEquals("", lentaCatalogPrice("95", "", true, 0))
        assertEquals("95", lentaCatalogPrice("95", "189.99", false, 500))
    }

    @Test fun oldQuantumPriceCannotSurviveUnitChange() {
        val old = LentaProduct(135324, "Томаты тепличные, весовые", "", "", "95", "card", "", "Йошкар-Ола")
        val fresh = old.copy(price = "189.99", isWeighted = true)
        val merged = mergeLentaDetails(old, fresh, false)
        assertEquals(true, merged.isWeighted)
        assertEquals("189.99", merged.price)
        assertEquals(true, merged.toStored().toProduct().isWeighted)
    }
}
