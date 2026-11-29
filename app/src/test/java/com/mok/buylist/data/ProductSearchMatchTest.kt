package com.mok.buylist.data

import org.junit.Assert.*
import org.junit.Test

class ProductSearchMatchTest {
    @Test fun shebaBrandMatchesBothScripts() {
        assertTrue(matchesProductName("Корм для кошек SHEBA", "Sheba"))
        assertTrue(matchesProductName("Корм для кошек Шеба", "Sheba"))
        assertTrue(matchesProductName("Корм для кошек SHEBA", "Шеба"))
        assertFalse(matchesProductName("Корм для кошек Whiskas", "Sheba"))
    }

    @Test fun ingredientOnlyMatchesAreExcluded() {
        assertFalse(matchesProductName("Печенье со сгущённым молоком", "молоко"))
        assertFalse(matchesProductName("Шоколад с молоком", "молоко"))
        assertFalse(matchesProductName("Конфеты со вкусом молока", "молоко"))
        assertTrue(matchesProductName("Молоко пастеризованное 1 л", "молоко"))
        assertTrue(matchesProductName("Сгущённое молоко", "молоко"))
        assertTrue(matchesProductName("Молоко без лактозы", "молоко"))
        assertTrue(matchesProductName("Молоко 1,4 л", "молоко 1,4"))
    }

    @Test fun mainProductTypeExcludesMarketingNames() {
        assertFalse(matchesProductName("Конфеты Птичье молоко", "Молоко"))
        assertFalse(matchesProductName("Вафли Топлёное молоко", "Молоко"))
        assertFalse(matchesProductName("Конфеты «Молоко»", "мол"))
        assertFalse(matchesProductName("«Птичье молоко» конфеты", "молоко"))
        assertFalse(matchesProductName("Птичье молоко конфеты", "молоко"))
        assertFalse(matchesProductName("Напиток молоко кокосовое", "молоко"))
        assertTrue(matchesProductName("Молоко топлёное 1 л", "Молоко"))
        assertTrue(matchesProductName("Топлёное молоко 1 л", "Молоко"))
        assertTrue(matchesProductName("Простоквашино молоко 1 л", "молоко"))
        assertTrue(matchesProductName("Молоко «Простоквашино» 1 л", "простоквашино"))
        assertTrue(matchesProductName("Конфеты Птичье молоко", "Конфеты молоко"))
        assertTrue(matchesProductName("Конфеты с молоком", "Конфеты молоко"))
        assertTrue(matchesProductName("Вафли Топлёное молоко", "вафли молоко"))
        assertTrue(matchesProductName("«Птичье молоко» конфеты", "конфеты молоко"))
        assertTrue(matchesProductName("Птичье молоко конфеты", "конфеты молоко"))
        assertTrue(matchesProductName("Конфеты Птичье молоко", "птичье молоко"))
        assertFalse(matchesProductName("Чипсы Сыр", "сыр"))
        assertTrue(matchesProductName("Чипсы Сыр", "чипсы сыр"))
        assertTrue(matchesProductName("Гречка ядрица", "греч"))
    }

    @Test fun unrelatedFoodAndNonFoodTypesDoNotMatchMilk() {
        val unrelated = listOf(
            "Аромадиффузор, клубничное молоко",
            "Аромадиффузор «Клубничное молоко»",
            "Диффузор ароматический Клубничное молоко",
            "Вспениватель молока",
            "Капучинатор для молока",
            "Сироп Топлёное молоко",
            "Вино Клубничное молоко",
            "Спрей Кокосовое молоко",
            "Устройство вспенивания молока",
        )
        unrelated.forEach { title ->
            assertFalse(title, matchesProductName(title, "молоко"))
            assertFalse(title, matchesProductName(title, "мол"))
        }
        assertTrue(matchesProductName("Клубничное молоко 500 мл", "молоко"))
        assertTrue(matchesProductName("Молоко клубничное 500 мл", "молоко"))
        assertTrue(matchesProductName("Аромадиффузор, клубничное молоко", "аромадиффузор молоко"))
        assertTrue(matchesProductName("Вспениватель молока", "вспениватель молоко"))
        assertTrue(matchesProductName("Сироп Топлёное молоко", "сироп молоко"))
        assertTrue(matchesProductName("Вино Клубничное молоко", "вино молоко"))
    }

    @Test fun prefixAndExplicitQualifierQueriesRemainAvailable() {
        assertTrue(matchesProductName("Молоко пастеризованное", "мол"))
        assertTrue(matchesProductName("Молочник керамический", "мол"))
        assertFalse(matchesProductName("Конфеты «Молочник»", "мол"))
        assertTrue(matchesProductName("Печенье со сгущённым молоком", "печенье"))
        assertTrue(matchesProductName("Печенье со сгущённым молоком", "печенье со сгущенным молоком"))
        assertFalse(matchesProductName("Сухарики с сыром", "сыр"))
        assertTrue(matchesProductName("Сыр Российский", "сыр"))
        assertFalse(matchesProductName("Кисель", "ель"))
    }
}
