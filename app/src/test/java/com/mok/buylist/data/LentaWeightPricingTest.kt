package com.mok.buylist.data

import org.junit.Assert.*
import org.junit.Test

class LentaWeightPricingTest {
    @Test fun missingPackageDoesNotHideKnownPriceOfPackagedGoods() {
        val paper = LentaProduct(786403L, "Бумага туалетная VEIRO DELICATE 3 слоя, 8шт",
            "", "", "179.99", "card", "4670024935969", "address", storeId = 50, channel = "locc")
        val cleaner = paper.copy(id = 591078L, name = "Стеклоочиститель DE ICER Антилед, 500мл", price = "199.99")
        assertFalse(likelyLentaWeight(paper.name, paper.pack))
        assertEquals("179.99", paper.toStored().toProduct().price)
        assertFalse(likelyLentaWeight(cleaner.name, cleaner.pack))
        assertEquals("199.99", cleaner.toStored().toProduct().price)
        val onion = paper.copy(name = "Лук красный вес 1кг", price = "69.99")
        assertTrue(likelyLentaWeight(onion.name, onion.pack))
        assertEquals("", onion.toStored().toProduct().price)
        assertTrue(likelyLentaWeight("Томаты весовые 500г", ""))
        assertTrue(likelyLentaWeight("Куриное филе", ""))
        assertEquals("", paper.copy(isWeighted = true, price = "").toStored().toProduct().price)
    }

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
