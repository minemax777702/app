package com.mok.buylist.ui

import org.junit.Assert.*
import org.junit.Test

class ProductFamilyCandidateTest {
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
