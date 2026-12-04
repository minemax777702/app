package com.mok.buylist.ui

import org.junit.Assert.*
import org.junit.Test

class ProductFamilyCandidateTest {
    @Test fun familyTitleDoesNotIncludePackage() {
        assertEquals("Колбаса вареная ВЯЗАНКА Молокуша", productFamilyDisplayName("Колбаса вареная ВЯЗАНКА Молокуша, 400г"))
        assertEquals("Квас Очаковский", productFamilyDisplayName("Квас Очаковский 2л"))
        assertEquals("Молоко Бренд 3,2%", productFamilyDisplayName("Молоко Бренд 3,2% 1л"))
    }

    @Test fun familyNamesAreShortAndIndependentOfVariantOrder() {
        val sheba = listOf("Корм влажный для взрослых кошек SHEBA Ломтики в желе с телятиной, 75г",
            "Sheba влажный корм с курицей 85г", "Корм SHEBA с индейкой 75г")
        assertEquals("Влажный корм Sheba", productFamilyDisplayName(sheba))
        assertEquals(productFamilyDisplayName(sheba), productFamilyDisplayName(sheba.reversed()))
        assertNotEquals("Влажный корм Sheba", productFamilyDisplayName(sheba + "Корм сухой Sheba"))
        assertNotEquals("Влажный корм Sheba", productFamilyDisplayName(sheba + "Влажный корм другой марки"))
        assertEquals("Квас Очаковский", productFamilyDisplayName(listOf("Квас ОЧАКОВО Очаковский, 2л",
            "Квас Очаковский двойного брожения 2л")))
        assertEquals("Апельсины", productFamilyDisplayName(listOf("Апельсины, весовые", "Апельсины")))
        assertEquals("Квас Очаковский мятный", productFamilyDisplayName("Квас Очаковский мятный 2л"))
    }

    @Test fun groupSearchMatchesShortTitleAndOriginalVariantNames() {
        val first = FamilySelectionProduct("a", "Корм влажный для кошек SHEBA с телятиной", "", false)
        val second = first.copy(key = "b", name = "Корм влажный SHEBA с индейкой")
        val group = familySelectionEntries(listOf(first, second), mapOf("family:a" to setOf("a", "b")), emptySet()).single()
        assertEquals("Влажный корм Sheba", group.title)
        assertTrue(group.matches("Влажный корм Sheba"))
        assertTrue(group.matches("индейкой"))
        assertEquals(first.name, familySelectionEntries(listOf(first), emptyMap(), emptySet()).single().title)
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
        val variants = productFamilyCandidates(rows).values.first { it.map { row -> row.key }.toSet() == setOf("lenta:101", "lenta:102") }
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
    @Test fun snickersSuperDifferentShopLabelsAndSamePackageAreSuggested() {
        val short = "Шоколадные батончики SNICKERS Super, 80г"
        val detailed = "Шоколадный батончик с карамелью арахисом и нугой Snickers Super 80г в ассортименте."
        val key = productFamilyCandidate(short)
        assertNotNull(key)
        assertEquals(key, productFamilyCandidate(detailed))
        assertEquals(key, productFamilyCandidate("Сникерс Супер 95 g"))
        assertEquals(key, productFamilyCandidateKey("Snickers Super", "80г"))
        assertEquals("SNICKERS Super", productFamilyDisplayName(short))
        assertNotEquals(key, productFamilyCandidate("Шоколадный батончик Snickers Super dark 80г"))
        assertNotEquals(key, productFamilyCandidate("Шоколадный батончик Snickers Super с миндалём 80г"))
        assertNotEquals(key, productFamilyCandidate("Мороженое Snickers Super 80г"))
        assertNotEquals(key, productFamilyCandidate("Шоколадный батончик Snickers mini 80г"))
        assertNotEquals(key, productFamilyCandidate("Шоколадный батончик Snickers Super без карамели 80г"))
        assertNotEquals(key, productFamilyCandidate("Шоколадный батончик Snickers Super 2 шт 80г"))
        assertNull(productFamilyCandidateKey(short, "95г"))
        val first = com.mok.buylist.data.CustomProduct("a", short, updatedAt = 1L, estimatedPriceKopecks = 8999L)
        val second = first.copy(id = "b", name = detailed, estimatedPriceKopecks = 10999L)
        val rows = listOf(ProductSearchRow.custom(first), ProductSearchRow.custom(second))
        val variants = productFamilyCandidates(rows).values.single()
        assertEquals(listOf("custom:a", "custom:b"), variants.map { it.key })
        assertEquals(listOf(8999L, 10999L), variants.map { it.price })
        assertTrue(productFamilyCandidates(rows, setOf("custom:b")).isEmpty())
    }

    @Test fun decimalPercentAndKnownWordFormsStaySafe() {
        assertEquals(productFamilyCandidate("Молоко Бренд 3,2% 1л"), productFamilyCandidate("МОЛОКО бренд 3.2% 900мл"))
        assertNotEquals(productFamilyCandidate("Молоко Бренд 3,2% 1л"), productFamilyCandidate("Молоко Бренд 2,3% 1л"))
        assertEquals(productFamilyCandidate("Шоколадные батончики Mars 80г"),
            productFamilyCandidate("Шоколадный батончик MARS 90г"))
    }

    @Test fun selectionCoverUsesCheapestKnownProductImage() {
        val expensive = FamilySelectionProduct("lenta:1", "Товар 80г", "80г", false,
            imageUrl = "https://cdn.api.lenta.com/expensive", priceKopecks = 11999L)
        val cheap = expensive.copy(key = "lenta:2", imageUrl = "https://cdn.api.lenta.com/cheap", priceKopecks = 8999L)
        val group = familySelectionEntries(listOf(expensive, cheap), mapOf("family:a" to setOf(expensive.key, cheap.key)), emptySet()).single()
        assertEquals(cheap.key, group.representative.key)
        assertEquals(cheap.imageUrl, group.representative.imageUrl)
    }

    @Test fun manualSelectionNeverSplitsExistingGroupsOrIncludesExcludedProducts() {
        fun row(key: String, weighted: Boolean = false) = FamilySelectionProduct(key, key, "", weighted)
        val groups = mapOf("family:1" to setOf("a", "b"), "family:2" to setOf("c", "d"))
        val entries = familySelectionEntries(listOf(row("a"), row("b"), row("c"), row("d"), row("e"), row("f", true), row("g")), groups, setOf("g"))
        assertEquals(setOf(setOf("a","b"), setOf("c","d"), setOf("e"), setOf("f")), entries.map { it.members }.toSet())
        val selected = expandedFamilySelection(groups, setOf("a","c","e"))
        assertEquals(setOf("a","b","c","d","e"), selected)
        assertEquals(selected, confirmProductFamily(groups, selected).values.single())
        assertFalse(familySelectionEntries(listOf(row("a"), row("b")), groups, setOf("b")).any { "a" in it.members })
    }

    @Test fun weightedAndPlainOrangesCanBeSuggestedAndSelected() {
        val first = com.mok.buylist.data.CustomProduct("a", "Апельсины", updatedAt = 1L)
        val second = first.copy(id = "b", name = "Апельсины, весовые", isWeighted = true)
        val third = first.copy(id = "c", name = "Апельсины красные", isWeighted = true)
        val rows = listOf(first, second, third).map { ProductSearchRow.custom(it) }
        assertEquals(setOf("custom:a", "custom:b"), productFamilyCandidates(rows).values.single().map { it.key }.toSet())
        val entries = familySelectionEntries(listOf(
            FamilySelectionProduct("a", first.name, "", false),
            FamilySelectionProduct("b", second.name, "", true)
        ), emptyMap(), emptySet())
        assertEquals(setOf("a", "b"), entries.flatMap { it.members }.toSet())
    }

    @Test fun incompleteCachedGroupRemainsVisibleAndSelectionPreservesAllMembers() {
        val row = FamilySelectionProduct("a", "Апельсины", "", true)
        val groups = mapOf("family:a" to setOf("a", "b"))
        val entry = familySelectionEntries(listOf(row), groups, emptySet()).single()
        assertEquals(setOf("a", "b"), entry.members)
        assertEquals(listOf(row), entry.products)
    }

    @Test fun confirmedPatternsRequireIndependentEvidenceAndNeverAutoMerge() {
        fun row(id: String, name: String) = ProductSearchRow.custom(
            com.mok.buylist.data.CustomProduct(id, name, updatedAt = 1L))
        val rows = listOf(
            row("a", "Чай Бренд листовой"), row("b", "Чай Бренд"),
            row("c", "Чай Марка листовой"), row("d", "Чай Марка"),
            row("e", "Чай Другой листовой"), row("f", "Чай Другой"),
            row("g", "Кофе Другой листовой")
        )
        val one = mapOf("family:1" to setOf("custom:a", "custom:b"))
        val two = one + ("family:2" to setOf("custom:c", "custom:d"))
        val expected = setOf("custom:e", "custom:f")
        assertFalse(productFamilyCandidates(rows, confirmed = one).values.any { it.map { row -> row.key }.toSet() == expected })
        assertTrue(productFamilyCandidates(rows, confirmed = two).values.any { it.map { row -> row.key }.toSet() == expected })
        assertFalse(productFamilyCandidates(rows, setOf("custom:f"), two).values.any { it.any { row -> row.key == "custom:f" } })
        assertEquals(2, two.size)
    }

    @Test fun sharedEngineGroupsFlavorsAndPackagesWithoutMixingCategoriesOrBrands() {
        val rows = listOf(
            FamilyCandidateItem("a", "Корм влажный Sheba с телятиной 75г"),
            FamilyCandidateItem("b", "Корм влажный Sheba с индейкой 85г"),
            FamilyCandidateItem("c", "Корм сухой Sheba 100г"),
            FamilyCandidateItem("d", "Корм влажный Другой с телятиной 75г"),
            FamilyCandidateItem("e", "Йогурт Бренд клубничный 3x200г"),
            FamilyCandidateItem("f", "Йогурт Бренд ванильный 400г"),
            FamilyCandidateItem("g", "Молоко Бренд 2,5% 1л"),
            FamilyCandidateItem("h", "Молоко Бренд 3,2% 900мл")
        )
        val suggestions = familySuggestions(rows)
        assertTrue(suggestions.any { it.members == setOf("a", "b") })
        assertTrue(suggestions.any { it.members == setOf("e", "f") })
        assertTrue(suggestions.any { it.members == setOf("g", "h") })
        assertFalse(suggestions.any { "c" in it.members || "d" in it.members })
        assertFalse(familySuggestions(rows, rejected = setOf(setOf("a", "b"))).any { it.members.containsAll(setOf("a", "b")) })
    }

    @Test fun realCatalogWetAndCannedPetFoodFormsOneFamily() {
        val items = listOf(
            FamilyCandidateItem("1", "Корм влажный для взрослых кошек SHEBA Кролик и индейка, ломтики в соусе, 75г"),
            FamilyCandidateItem("2", "Корм консервированный для взрослых кошек SHEBA Nature's Collection с лососем и горохом, 75г"),
            FamilyCandidateItem("3", "Корм консервированный для кошек SHEBA Нежный паштет в желе Говядина, 75г"),
            FamilyCandidateItem("4", "Корм влажный для взрослых собак CESAR Натуральное меню с говядиной, 80г"),
            FamilyCandidateItem("5", "Корм сухой для кошек SHEBA, 400г")
        )
        assertTrue(familySuggestions(items).any { it.members == setOf("1", "2", "3") })
        assertFalse(familySuggestions(items).any { "4" in it.members || "5" in it.members })
    }

    @Test fun transliterationAndUnknownExplicitFlavorsAreComparedWithoutChangingNames() {
        val items = listOf(
            FamilyCandidateItem("a", "Йогурт Ромашка со вкусом маракуйи 200г"),
            FamilyCandidateItem("b", "Йогурт Romashka со вкусом карамболы 300г"),
            FamilyCandidateItem("c", "Йогурт Romashka Organic со вкусом карамболы 300г"),
            FamilyCandidateItem("d", "Молоко Romashka 2,5% 1л"),
            FamilyCandidateItem("e", "Апельсины"),
            FamilyCandidateItem("f", "АПЕЛЬСИНЫ 1кг"),
            FamilyCandidateItem("g", "Апельсины, весовые", weighted = true)
        )
        val suggestions = familySuggestions(items)
        assertTrue(suggestions.any { it.members == setOf("a", "b") })
        assertFalse(suggestions.any { "c" in it.members || "d" in it.members })
        assertTrue(suggestions.any { it.members == setOf("e", "f", "g") })
        assertEquals("romashka", familyComparableWord("Ромашка"))
    }

    @Test fun multiwordBrandsAndFlavorPhrasesDoNotCollapseDistinctLines() {
        val items = listOf(
            FamilyCandidateItem("a", "Корм влажный Royal Canin с курицей 85г"),
            FamilyCandidateItem("b", "Корм консервированный ROYAL CANIN с индейкой 75г"),
            FamilyCandidateItem("c", "Корм влажный Royal Farm с курицей 85г"),
            FamilyCandidateItem("d", "Чипсы Lay's Зеленый лук 90г"),
            FamilyCandidateItem("e", "Чипсы Лэйс Сметана и зелень 100г"),
            FamilyCandidateItem("f", "Чипсы Lay's Max со вкусом бекона 100г"),
            FamilyCandidateItem("g", "Йогурт Бренд vanilla 200г"),
            FamilyCandidateItem("h", "Йогурт Бренд strawberry 300г")
        )
        val suggestions = familySuggestions(items)
        assertTrue(suggestions.any { it.members == setOf("a", "b") })
        assertTrue(suggestions.any { it.members == setOf("d", "e") })
        assertTrue(suggestions.any { it.members == setOf("g", "h") })
        assertFalse(suggestions.any { "c" in it.members || "f" in it.members })
    }

    @Test fun rejectionLeavesOtherCombinationsAvailable() {
        val items = listOf("a", "b", "c").map { FamilyCandidateItem(it, "Йогурт Бренд 200г") }
        val suggestions = familySuggestions(items, rejected = setOf(setOf("a", "b")))
        assertTrue(suggestions.any { it.members == setOf("a", "c") })
        assertTrue(suggestions.any { it.members == setOf("b", "c") })
        assertFalse(suggestions.any { it.members.containsAll(setOf("a", "b")) })
    }

    @Test fun learnedTitlesUseOnlyEvidenceFromConfirmedCards() {
        val rows = listOf(
            FamilyCandidateItem("a", "Йогурт Северный десерт черника 100г"),
            FamilyCandidateItem("b", "Йогурт Северный десерт ваниль 200г"),
            FamilyCandidateItem("c", "Йогурт Северный десерт 300г"),
            FamilyCandidateItem("d", "Йогурт Северный десерт Organic 300г"),
            FamilyCandidateItem("e", "Йогурт Другой десерт 300г")
        )
        val confirmed = mapOf("family:a" to setOf("a", "b"))
        val result = familySuggestions(rows, confirmed = confirmed, titles = mapOf("family:a" to "Йогурт Северный десерт"))
        assertTrue(result.any { it.members == setOf("a", "b", "c") })
        assertFalse(result.any { "d" in it.members || "e" in it.members })
    }

    @Test fun repeatedUnknownDescriptorsLearnWithinCategory() {
        val rows = listOf(
            FamilyCandidateItem("a", "Йогурт Альфа питахайя 200г"),
            FamilyCandidateItem("b", "Йогурт Альфа карамбола 200г"),
            FamilyCandidateItem("c", "Йогурт Бета питахайя 200г"),
            FamilyCandidateItem("d", "Йогурт Бета карамбола 200г"),
            FamilyCandidateItem("e", "Йогурт Гамма питахайя 200г"),
            FamilyCandidateItem("f", "Йогурт Гамма карамбола 200г"),
            FamilyCandidateItem("g", "Молоко Гамма питахайя 200г"),
            FamilyCandidateItem("h", "Молоко Гамма карамбола 200г")
        )
        val confirmed = mapOf("family:a" to setOf("a", "b"), "family:b" to setOf("c", "d"))
        assertFalse(familySuggestions(rows, confirmed = confirmed.filterKeys { it == "family:a" }).any { it.members == setOf("e", "f") })
        assertTrue(familySuggestions(rows, confirmed = confirmed).any { it.members == setOf("e", "f") })
        assertFalse(familySuggestions(rows, confirmed = confirmed).any { "g" in it.members || "h" in it.members })
    }

    @Test fun ambiguousPackagesAreNotGrouped() {
        assertNull(productFamilyCandidate("Йогурт Бренд натуральный 3x200г"))
        assertNull(productFamilyCandidate("Йогурт Бренд натуральный 200г + 50г"))
    }
    @Test fun coverDoesNotChangeCheapestPriceOrActualVariantName() {
        val a = FamilySelectionProduct("a", "Йогурт Бренд 100г", "", false, priceKopecks = 100)
        val b = a.copy(key = "b", name = "Йогурт Бренд 300г", priceKopecks = 300)
        val entry = familySelectionEntries(listOf(a, b), mapOf("family:a" to setOf("a", "b")), emptySet(),
            covers = mapOf("family:a" to "b"), variantTitles = mapOf("b" to "300 г")).single()
        assertEquals("b", entry.representative.key)
        assertEquals("от " + familySelectionPriceLabel(100, false), entry.priceLabel)
        assertEquals(b.name, entry.representative.name)
        assertTrue(entry.matches("300 г"))
    }
}
