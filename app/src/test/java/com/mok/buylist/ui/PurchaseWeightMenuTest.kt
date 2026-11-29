package com.mok.buylist.ui

import org.junit.Assert.*
import org.junit.Test

class PurchaseWeightMenuTest {
    @Test fun fixedPackagingUsesPieces() {
        assertFalse(canEditPurchaseWeight(false, "400 г", "Колбаса"))
        assertFalse(canEditPurchaseWeight(null, "", "Молоко 1,4 л"))
        assertFalse(canEditPurchaseWeight(null, "500 мл", "Напиток"))
        assertFalse(canEditPurchaseWeight(null, "400 г", "Колбаса"))
        assertFalse(canEditPurchaseWeight(null, "", "Бумага туалетная VEIRO DELICATE 3 слоя, 8шт"))
    }

    @Test fun explicitLooseGoodsOverridePackagingHint() {
        assertTrue(canEditPurchaseWeight(true, "500 г", "Томаты весовые"))
        assertTrue(canEditPurchaseWeight(null, "", "Томаты"))
        assertFalse(canEditPurchaseWeight(false, "", "Яйца"))
    }

    @Test fun massAndVolumeAreDistinct() {
        assertEquals(MeasureUnit.MASS, productMeasure("400 г", "")?.unit)
        assertEquals("400 г", productMeasure("400 г", "")?.displayAmount())
        assertEquals(MeasureUnit.VOLUME, productMeasure("500 мл", "")?.unit)
        assertEquals("500 мл", productMeasure("500 мл", "")?.displayAmount())
        assertEquals("1,4 л", productMeasure("", "Молоко 1,4 л")?.displayAmount())
    }
}
