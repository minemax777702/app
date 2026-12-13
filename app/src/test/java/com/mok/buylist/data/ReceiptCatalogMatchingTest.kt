package com.mok.buylist.data

import java.math.BigDecimal
import org.junit.Assert.*
import org.junit.Test

class ReceiptCatalogMatchingTest {
    private fun line(name: String, weighted: Boolean = true, price: Long = 12999, code: String = "") =
        ReceiptLine(name, if (weighted) 11 else 0, BigDecimal.ONE, price, price, code)

    @Test fun receiptWeightLabelFindsExistingStoreArticle() {
        val magnit = ReceiptCatalogOption("magnit", "Апельсины", true, 12999, official = true)
        val duplicate = ReceiptCatalogOption("receipt", "АПЕЛЬСИНЫ 1кг", true, null)
        val lenta = ReceiptCatalogOption("lenta", "Апельсины, весовые", true, 12999, storeLinked = false, official = true)
        val result = receiptCatalogMatch(line("АПЕЛЬСИНЫ 1кг"), listOf(magnit, duplicate, lenta))
        assertEquals("magnit", result.suggested)
        assertEquals(setOf("magnit", "receipt"), result.options.map { it.key }.toSet())
    }

    @Test fun provisionalReceiptCardDoesNotPreventProviderLookup() {
        val receipt = line("АПЕЛЬСИНЫ 1кг")
        val own = ReceiptCatalogOption("receipt", "Апельсины", true, 12999)
        val official = ReceiptCatalogOption("magnit", "Апельсины", true, 12999, official = true)
        assertTrue(shouldLookupReceiptCatalog(receipt, receiptCatalogMatch(receipt, listOf(own))))
        assertFalse(shouldLookupReceiptCatalog(receipt, receiptCatalogMatch(receipt, listOf(official))))
        assertEquals("magnit", receiptCatalogMatch(receipt, listOf(own, official)).suggested)
        assertEquals("magnit", receiptCatalogMatch(receipt, listOf(own, official.copy(price = 13999))).suggested)
    }

    @Test fun unpricedOfficialCardStillRequiresLookup() {
        val receipt = line("БАНАНЫ 1кг")
        val own = ReceiptCatalogOption("magnit", "Бананы", true, null, official = true)
        assertTrue(shouldLookupReceiptCatalog(receipt, receiptCatalogMatch(receipt, listOf(own))))
    }

    @Test fun liveProviderResultReplacesUnpricedLocalCopy() {
        val receipt = line("БАНАНЫ 1кг")
        val own = ReceiptCatalogOption("magnit", "Бананы", true, null, official = true)
        val remote = MagnitProduct("123", "Бананы", 11999, null, true, "", null)
        val live = own.copy(price = remote.priceKopecks, magnit = remote)
        val result = receiptCatalogMatch(receipt, listOf(own, live))
        assertEquals("magnit", result.suggested)
        assertEquals(11999L, result.options.single().price)
        assertEquals(remote, result.options.single().magnit)
    }

    @Test fun officialPackagedCardWinsOverExactReceiptDuplicateWithoutDependingOnPrice() {
        val receipt = line("МОЛОКО 2,5% 1л", false)
        val local = ReceiptCatalogOption("receipt", "МОЛОКО 2,5% 1л", false, 12999)
        val official = ReceiptCatalogOption("catalog", "Молоко 2,5% 1000 мл", false, 15000, official = true)
        val match = receiptCatalogMatch(receipt, listOf(local, official))
        assertEquals("catalog", match.suggested)
        assertFalse(shouldLookupReceiptCatalog(receipt, match))
    }

    @Test fun differentOfficialArticlesCannotBeChosenByReceiptPrice() {
        val receipt = line("ЯБЛОКИ Гала 1кг")
        val first = ReceiptCatalogOption("a", "Яблоки Гала", true, 12999, official = true)
        val second = first.copy(key = "b", price = 14000)
        val match = receiptCatalogMatch(receipt, listOf(first, second))
        assertNull(match.suggested)
        assertTrue(shouldLookupReceiptCatalog(receipt, match))
    }

    @Test fun shortSearchFindsGrapesWithHyphenAndReorderedWords() = kotlinx.coroutines.runBlocking {
        val receipt = line("ВИНОГРАД Кишмиш белый 1кг")
        val provider = ReceiptCatalogOption("grape", "Виноград белый Киш-Миш", true, 25000, official = true)
        val unrelated = provider.copy(key = "black", name = "Виноград Киш-Миш черный")
        val queries = mutableListOf<String>()
        val lookup = lookupReceiptCatalog(receipt, false) { query ->
            queries += query
            if (query.equals("ВИНОГРАД Кишмиш", true)) listOf(provider, unrelated) else emptyList()
        }
        assertFalse(lookup.failed)
        assertTrue(queries.size > 1)
        assertEquals("grape", receiptCatalogMatch(receipt, lookup.options).suggested)
    }

    @Test fun alternateWeightedQueryExposesCompetingProviderArticles() = kotlinx.coroutines.runBlocking {
        val receipt = line("ЯБЛОКИ Гала 1кг")
        val first = ReceiptCatalogOption("a", "Яблоки Гала", true, 12999, official = true)
        val second = first.copy(key = "b", name = "Гала Яблоки")
        var count = 0
        val match = CatalogResolver(emptyList(), {
            if (++count == 1) listOf(first) else listOf(second)
        }).providerMatch(receipt)
        assertTrue(count >= 2)
        assertEquals(setOf("a", "b"), match.options.map { it.key }.toSet())
        assertNull(match.suggested)
    }

    @Test fun failedEarlierQueryKeepsFallbackCandidatesForManualReview() = kotlinx.coroutines.runBlocking {
        val receipt = line("ЯБЛОКИ Гала 1кг")
        val provider = ReceiptCatalogOption("gala", "Яблоки Гала", true, 12999, official = true)
        var calls = 0
        val lookup = lookupReceiptCatalog(receipt, false) {
            if (++calls == 1) null else listOf(provider)
        }
        assertTrue(lookup.failed)
        assertEquals(listOf(provider), lookup.options)
    }

    @Test fun galaSearchFallsBackToCultivarWithoutConfusingPackOrSort() = kotlinx.coroutines.runBlocking {
        val receipt = line("ЯБЛОКИ Гала 1кг")
        val provider = ReceiptCatalogOption("gala", "Яблоки Гала", true, 12999, official = true)
        val other = provider.copy(key = "other", name = "Яблоки Гала Барон")
        val packed = provider.copy(key = "pack", name = "Яблоки Гала", weighted = false)
        val lookup = lookupReceiptCatalog(receipt, false) { query ->
            if (query.equals("Гала", true)) listOf(other, packed, provider) else emptyList()
        }
        assertFalse(lookup.failed)
        assertEquals("gala", receiptCatalogMatch(receipt, lookup.options).suggested)
    }

    @Test fun provisionalExactCardDoesNotHideSimilarOfficialArticle() {
        val receipt = line("Виноград Кишмиш белый 1кг")
        val provisional = ReceiptCatalogOption("local", receipt.name, true, null)
        val official = ReceiptCatalogOption("remote", "Виноград Кишмиш", true, 12999, official = true)
        val review = receiptCatalogReview(receipt, listOf(provisional, official))
        assertNull(review.suggested)
        assertTrue(review.options.any { it.key == "remote" })
    }

    @Test fun priceCannotIdentifyAnUnrelatedProduct() {
        val other = ReceiptCatalogOption("other", "Мандарины", true, 12999, official = true)
        assertTrue(receiptCatalogMatch(line("Апельсины"), listOf(other)).options.isEmpty())
    }

    @Test fun neverMergeDifferentFixedPackagesOrFatPercentages() {
        val milk = ReceiptCatalogOption("milk", "Молоко 2,5% 1л", false, 10000)
        assertNull(receiptCatalogMatch(line("Молоко 3,2% 1л", false), listOf(milk)).suggested)
        assertNull(receiptCatalogMatch(line("Молоко 2,5% 500мл", false), listOf(milk)).suggested)
        assertEquals("milk", receiptCatalogMatch(line("Молоко 2.5% 1000 мл", false), listOf(milk)).suggested)
    }

    @Test fun currentPriceDifferenceDoesNotPreventUniqueNameMatch() {
        val row = ReceiptCatalogOption("a", "Апельсины, весовые", true, 13499)
        assertEquals("a", receiptCatalogMatch(line("АПЕЛЬСИНЫ 1кг"), listOf(row)).suggested)
    }

    @Test fun ambiguityRequiresAChoiceInsteadOfCreatingDuplicate() {
        val first = ReceiptCatalogOption("a", "Апельсины", true, 12999, official = true)
        val second = first.copy(key = "b")
        val match = receiptCatalogMatch(line("Апельсины"), listOf(first, second))
        assertNull(match.suggested)
        assertEquals(2, match.options.size)
    }

    @Test fun confirmedBarcodeWinsButWrongSalesUnitIsRejected() {
        val first = ReceiptCatalogOption("a", "Товар", false, 2000, codes = setOf("4607078115627"), storeLinked = false)
        val second = first.copy(key = "b", weighted = true)
        assertEquals("a", receiptCatalogMatch(line("Другое название", false, code = "4607078115627"), listOf(first, second)).suggested)
    }
    @Test fun packageFieldCannotMatchAProductInAnotherStore() {
        val other = ReceiptCatalogOption("other", "Молоко Бренд", false, 10000, storeLinked = false, pack = "1л")
        assertTrue(receiptCatalogMatch(line("Молоко Бренд 1л", false), listOf(other)).options.isEmpty())
        assertEquals("other", receiptCatalogMatch(line("Молоко Бренд 1л", false), listOf(other.copy(storeLinked = true))).suggested)
    }

    @Test fun equalNamesWithoutProviderEvidenceRequireExplicitSelection() {
        val first = ReceiptCatalogOption("a", "Апельсины", true, 12999)
        val second = first.copy(key = "b", price = 14000)
        val match = receiptCatalogMatch(line("Апельсины"), listOf(first, second))
        assertEquals(2, match.options.size)
        assertNull(match.suggested)
        assertFalse(match.allowCreate)
    }

    @Test fun competingBarcodeClaimsCannotBeResolvedByPriceOrStore() {
        val code = "4607078115627"
        val first = ReceiptCatalogOption("a", "Молоко", false, 12999, setOf(code))
        val second = first.copy(key = "b", price = 14000, storeLinked = false)
        val match = receiptCatalogMatch(line("Молоко", false, code = code), listOf(first, second))
        assertEquals(2, match.options.size)
        assertNull(match.suggested)
        assertFalse(match.allowCreate)
    }

    @Test fun resolverCachesProviderPagesAndNeverAutoSelectsIncompleteSearch() = kotlinx.coroutines.runBlocking {
        val receipt = line("ЯБЛОКИ Гала 1кг")
        val option = ReceiptCatalogOption("gala", "Яблоки Гала", true, 12999, official = true)
        var calls = 0
        val resolver = CatalogResolver(emptyList(), {
            if (++calls == 1) null else listOf(option)
        })
        val first = resolver.resolve(receipt)
        val count = calls
        val repeated = resolver.resolve(receipt)
        assertEquals(first, repeated)
        assertEquals(count, calls)
        assertTrue(first.lookupFailed)
        assertNull(first.suggested)
        assertNull(resolver.providerMatch(receipt).suggested)
    }

    @Test fun resolverPreservesOfflineConfirmedCardAndRejectsAmbiguousNormalization() = kotlinx.coroutines.runBlocking {
        val receipt = line("Апельсины")
        val card = ReceiptCatalogOption("a", "Апельсины", true, 12999, official = true)
        val local = CatalogResolver(listOf(card), { error("Local confirmed card must not request the network") })
        assertEquals("a", local.resolve(receipt).suggested)
        val ambiguous = CatalogResolver(emptyList(), { listOf(card, card.copy(key = "b", price = 9999)) })
        val match = ambiguous.providerMatch(receipt)
        assertEquals(2, match.options.size)
        assertNull(match.suggested)
        assertFalse(match.allowCreate)
    }

    @Test fun conflictingUnitOrUuidForSameKeyBlocksAutomaticIdentity() {
        val receipt = line("Апельсины")
        val first = ReceiptCatalogOption("a", "Апельсины", true, 12999, official = true, productUuid = "uuid-a")
        for (second in listOf(first.copy(weighted = false), first.copy(productUuid = "uuid-b"))) {
            val result = receiptCatalogMatch(receipt, listOf(first, second))
            assertNull(result.suggested)
            assertFalse(result.allowCreate)
            assertTrue(result.options.isEmpty())
        }
    }

    @Test fun contradictoryProviderPagesDoNotOverwriteIdentityEvidence() = kotlinx.coroutines.runBlocking {
        val receipt = line("ЯБЛОКИ Гала 1кг")
        val first = ReceiptCatalogOption("a", "Яблоки Гала", true, 12999, official = true)
        var calls = 0
        val lookup = lookupReceiptCatalog(receipt, false) {
            if (++calls == 1) listOf(first) else listOf(first.copy(weighted = false))
        }
        assertTrue(calls >= 2)
        assertEquals(2, lookup.options.size)
        val match = receiptCatalogMatch(receipt, lookup.options)
        assertNull(match.suggested)
        assertFalse(match.allowCreate)
    }

    @Test fun aKnownBarcodeWithIncompatibleUnitBlocksNewCard() {
        val other = ReceiptCatalogOption("other", "Апельсины", false, 12999, codes = setOf("4607078115627"))
        val result = receiptCatalogMatch(line("Апельсины 1кг", code = "4607078115627"), listOf(other))
        assertFalse(result.allowCreate)
        assertNull(result.suggested)
    }

    @Test fun verifiedLocalBarcodeResolvesOfflineEvenWithoutCurrentPrice() = kotlinx.coroutines.runBlocking {
        val code = "4607078115627"
        val receipt = line("Иное название", false, code = code)
        val card = ReceiptCatalogOption("a", "Молоко", false, null, setOf(code))
        val resolver = CatalogResolver(listOf(card), { error("Confirmed barcode needs no network") })
        assertEquals("a", resolver.resolve(receipt).suggested)
        val conflicting = CatalogResolver(listOf(card, card.copy(key = "b")), { error("Do not bypass conflict") })
        assertNull(conflicting.resolve(receipt).suggested)
        assertFalse(conflicting.resolve(receipt).allowCreate)
    }

    @Test fun incompleteProviderLookupDoesNotAuthorizeNewCard() = kotlinx.coroutines.runBlocking {
        val resolver = CatalogResolver(emptyList(), { null })
        val result = resolver.resolve(line("Незнакомый товар", false))
        assertTrue(result.lookupFailed)
        assertNull(result.suggested)
        assertFalse(result.allowCreate)
    }

    @Test fun providerPagesPreserveEarlierCodesAndConflictingUnits() {
        val first = ReceiptCatalogOption("a", "Молоко", false, 100, setOf("4607078115627"), official = true)
        val rows = CatalogCandidateAccumulator()
        rows.add(first)
        rows.add(first.copy(codes = emptySet(), price = 200))
        rows.add(first.copy(weighted = true))
        assertEquals(2, rows.size)
        assertTrue(rows.options().first().codes.contains("4607078115627"))
        assertNull(receiptCatalogMatch(line("Молоко", false, code = "4607078115627"), rows.options()).suggested)
    }

}
