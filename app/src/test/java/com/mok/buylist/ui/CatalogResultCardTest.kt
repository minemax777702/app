package com.mok.buylist.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class CatalogResultCardTest {
    @Test fun packagePricesUseOneSubtitleLine() {
        assertEquals("Лента · 824,98 ₽/кг", catalogResultSubtitle("Лента", "824,98 ₽/кг", false, ""))
        assertEquals("Магнит · 311,09 ₽/кг", catalogResultSubtitle("Магнит", "311,09 ₽/кг", false, ""))
    }

    @Test fun weightedPriceIsNotDuplicatedInSubtitle() {
        assertEquals("Лента", catalogResultSubtitle("Лента", "359,00 ₽/кг", true, ""))
        assertEquals(formatUiMoney(35900) + "/кг", catalogResultPrice(35900, true))
    }

    @Test fun missingPriceAndStoreComparisonAreConsistent() {
        assertEquals("—", catalogResultPrice(null, false))
        assertEquals("Магнит · Лента: 269,99 ₽", catalogResultSubtitle("Магнит", null, false, "Лента: 269,99 ₽"))
    }
}
