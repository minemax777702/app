package com.mok.buylist.ui

import org.junit.Assert.*
import org.junit.Test

class ProductFamilyCandidateTest {
    @Test fun familyTitleDoesNotIncludePackage() {
        assertEquals("Колбаса вареная ВЯЗАНКА Молокуша", productFamilyDisplayName("Колбаса вареная ВЯЗАНКА Молокуша, 400г"))
        assertEquals("Квас Очаковский", productFamilyDisplayName("Квас Очаковский 2л"))
        assertEquals("Молоко Бренд 3,2%", productFamilyDisplayName("Молоко Бренд 3,2% 1л"))
    }

    @Test fun removingOneMemberPreservesOtherMembersAndDissolvesPairs() {
        val groups = mapOf("family:1" to setOf("a", "b", "c"), "family:2" to setOf("d", "e"))
        val remaining = removeProductFamilyMember(groups, "family:1", "a")
        assertEquals(setOf("b", "c"), remaining["family:1"])
        assertEquals(mapOf("family:2" to setOf("d", "e")), removeProductFamilyMember(remaining, "family:1", "b"))
    }

    @Test fun cheapestKnownPackageProvidesCover() {
        val rows = listOf(ProductSearchRow("unknown", null, null), ProductSearchRow("expensive", 30000L, null),
            ProductSearchRow("cheap", 10000L, null))
        assertEquals("cheap", cheapestFamilyVariant(rows)?.key)
    }

    @Test fun packageSizeAndWordOrderDoNotPreventSuggestion() {
        assertEquals(productFamilyCandidate("Колбаса Вязанка Молокуша вареная 400г"),
            productFamilyCandidate("Колбаса вареная ВЯЗАНКА Молокуша, 450г"))
        assertNotNull(productFamilyCandidate("Колбаса Вязанка Молокуша вареная 400г"))
    }
    @Test fun twoWordBrandAndProductNamesAreSuggested() {
        val one = productFamilyCandidate("Квас Очаковский 1л")
        assertNotNull(one)
        assertEquals(one, productFamilyCandidate("Очаковский квас 2л"))
        assertNotEquals(one, productFamilyCandidate("Квас другой 2л"))
        assertNull(productFamilyCandidate("Квас 1л"))
    }
    @Test fun ochakovskyManufacturerAndFermentationLabelsAreSuggestedTogether() {
        val name = "Квас ОЧАКОВО Очаковский, 2л"
        val other = "Квас Очаковский двойного брожения 2л"
        val key = productFamilyCandidate(name)
        assertNotNull(key)
        assertEquals(key, productFamilyCandidate(other))
        assertEquals(key, productFamilyCandidate("Квас Очаковский 1л"))
        assertNotEquals(key, productFamilyCandidate("Квас Очаковский мятный 2л"))
        assertNotEquals(key, productFamilyCandidate("Квас Очаковский 0,5% 2л"))
        assertNotEquals(key, productFamilyCandidate("Квас Очаковский тройного брожения 2л"))
        assertNotEquals(productFamilyCandidate("Квас Другой 2л"),
            productFamilyCandidate("Квас Другой двойного брожения 2л"))
    }

    @Test fun ochakovskyVariantsKeepIndependentCatalogKeysAndPrices() {
        val first = com.mok.buylist.data.LentaProduct(101L, "Квас ОЧАКОВО Очаковский, 2л",
            "", "2л", "129.99", "card", "", "address", isWeighted = false)
        val second = first.copy(id = 102L, name = "Квас Очаковский двойного брожения 2л", price = "149.99")
        val third = first.copy(id = 103L, name = "Квас Очаковский мятный 2л")
        val rows = listOf(ProductSearchRow.lenta(first, 12999L), ProductSearchRow.lenta(second, 14999L),
            ProductSearchRow.lenta(third, 12999L))
        val variants = productFamilyCandidates(rows).values.single()
        assertEquals(listOf("lenta:101", "lenta:102"), variants.map { it.key })
        assertEquals(listOf(12999L, 14999L), variants.map { it.price })
        val confirmed = confirmProductFamily(emptyMap(), variants.map { it.key }.toSet())
        assertEquals(setOf("lenta:101", "lenta:102"), confirmed.values.single())
    }

    @Test fun flavourAndFatContentRemainDistinct() {
        assertNotEquals(productFamilyCandidate("Йогурт Бренд клубничный 400г"),
            productFamilyCandidate("Йогурт Бренд ванильный 450г"))
        assertNotEquals(productFamilyCandidate("Молоко Бренд питьевое 2,5% 1л"),
            productFamilyCandidate("Молоко Бренд питьевое 3,2% 1л"))
    }
    @Test fun ambiguousPackagesAreNotGrouped() {
        assertNull(productFamilyCandidate("Йогурт Бренд натуральный 3x200г"))
        assertNull(productFamilyCandidate("Йогурт Бренд натуральный 200г + 50г"))
    }
}
