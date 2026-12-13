package com.mok.buylist.data

import org.junit.Assert.*
import org.junit.Test

class ProductSearchMatchTest {
    @Test fun brandSearchWorksRegardlessOfPositionAndScript() {
        assertTrue(matchesProductName("Корм для кошек SHEBA", "Sheba"))
        assertTrue(matchesProductName("Корм для кошек Шеба", "Sheba"))
        assertTrue(matchesProductName("Корм для собак Royal Canin", "royal can"))
        assertTrue(matchesProductName("Шоколад с орехами Ritter Sport", "ritter sport"))
        assertFalse(matchesProductName("Корм Whiskas", "Sheba"))
    }
    @Test fun secondaryMatchesAreRetainedButRankedBelowPrimaryProducts() {
        val query = "молоко"
        val primary = "Молоко пастеризованное 1 л"
        val secondary = "Конфеты Птичье молоко"
        assertTrue(matchesProductName(primary, query))
        assertTrue(matchesProductName(secondary, query))
        assertTrue(matchesProductName("Печенье с молоком", query))
        assertTrue(productSearchRank(primary, "", query) < productSearchRank(secondary, "", query))
    }
    @Test fun allTermsAndPartialWordsMatch() {
        assertTrue(matchesProductName("Топлёное молоко", "топлен мол"))
        assertTrue(matchesProductName("Сыр Российский", "россий сыр"))
        assertFalse(matchesProductName("Сыр Российский", "сыр голланд"))
        assertFalse(matchesProductName("Кисель", "молоко"))
    }

    @Test fun commonSearchUsesConfirmedCodesAndSeparatesRetrievalFromIdentity() {
        val code = "4607078115627"
        val search = CatalogSearchQuery(code)
        assertFalse(search.matches("Артикул $code", ""))
        assertTrue(search.matches("Молоко", codes = setOf(code.padStart(14, '0'))))
        assertTrue(CatalogSearchQuery("Шеба").matches("Корм SHEBA"))
        val byName = CatalogSearchQuery("молоко")
        assertTrue(byName.rank("Молоко") < byName.rank("Конфеты Птичье молоко"))
    }

}
