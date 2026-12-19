package com.mok.buylist.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ListPriceResolverTest {
    private val key = "custom:one"
    private val shop = ShoppingStore("shop", "Магнит", updatedAt = 1L)
    private val item = CustomProduct("one", "Молоко", updatedAt = 1L)
    private val offer = OutletPriceObservation("magnit", "992105", key, 100L, 7499L, false, "storefront")

    private fun model(price: Long? = null) = CatalogReadModel(emptyList(), listOf(item),
        emptyList(), emptyList(), emptyMap(), listOf(StoreProduct(shop.id, key, price, 1L)), listOf(shop))

    @Test
    fun repeatedLookupReadsOutletOnceAndDoesNotTouchHistory() = runBlocking {
        var loads = 0
        val resolver = ListPriceResolver(model(8999L), "", offer.outletId, {
            loads++
            listOf(offer, offer.copy(outletId = "992106", observedAt = 200L, priceKopecks = 100L),
                offer.copy(weighted = true, observedAt = 300L, priceKopecks = 200L))
        }, { error("Для известной цены архив не нужен") })
        repeat(500) { assertEquals(7499L, resolver.resolve(key, shop.id)) }
        assertEquals(1, loads)
        assertNull(resolver.resolve(key, shop.id, expectedWeighted = true))
    }

    @Test
    fun historyIsLazyScopedAndRespectsExclusions() = runBlocking {
        val old = PurchaseEvent("old", null, "Молоко", 6500L, "", 2, 100L, "", "", "", 0L,
            customProductId = item.id, storeId = shop.id)
        var loads = 0
        val resolver = ListPriceResolver(model(), "", "", { error("Филиал не выбран") }, {
            loads++
            listOf(old, old.copy(id = "new", boughtAt = 200L, unitPrice = 7200L),
                old.copy(id = "other", storeId = "other", boughtAt = 300L, unitPrice = 100L))
        })
        assertNull(resolver.resolve(key, shop.id, includeHistory = false))
        assertEquals(0, loads)
        assertEquals(7200L, resolver.resolve(key, shop.id))
        assertEquals(6500L, resolver.resolve(key, shop.id, excludedEventId = "new"))
        assertEquals(1, loads)
        assertEquals("", plannedStoreForRepeat(old.copy(storeId = "deleted"), model()))
        assertEquals(shop.id, plannedStoreForRepeat(old, model()))
    }

    @Test
    fun archivedTotalUsesHistoricalUnitPriceAndWeight() {
        val event = PurchaseEvent("weight", null, "Яблоки", 20000L, "", 1, 100L, "", "", "", 0L,
            customProductId = item.id, weightGrams = 350)
        val trip = ArchivedList(completedAt = 100L, itemCount = 2, items = "Яблоки\nХлеб",
            purchaseEvents = encodePurchaseEvent(event) + "\n")
        assertEquals(PartialAmount(7000L, 1, 1), archivedPurchaseTotal(trip))
    }

    @Test
    fun missingQuotesAreCachedOnlyWithinOneTransaction() = runBlocking {
        var outletReads = 0
        var historyReads = 0
        fun resolver() = ListPriceResolver(model(), "", offer.outletId, {
            outletReads++
            if (outletReads == 1) emptyList() else listOf(offer)
        }, {
            historyReads++
            emptyList()
        })
        val first = resolver()
        repeat(500) { assertNull(first.resolve(key, shop.id)) }
        assertEquals(1, outletReads)
        assertEquals(1, historyReads)
        assertEquals(7499L, resolver().resolve(key, shop.id))
        assertEquals(2, outletReads)
        assertEquals(1, historyReads)
    }

    @Test
    fun invalidRequestsDoNotLoadPricesOrHistory() = runBlocking {
        val resolver = ListPriceResolver(model(8999L), "", offer.outletId,
            { error("Неожиданный запрос цен") }, { error("Неожиданный запрос истории") })
        assertNull(resolver.resolve("", shop.id))
        assertNull(resolver.resolve(key, ""))
        assertNull(resolver.resolve(key, "deleted"))
        assertNull(resolver.resolve(key, shop.id, expectedWeighted = true))
    }

    @Test
    fun receiptIndexesAreScopedToOneSnapshot() {
        val first = model()
        org.junit.Assert.assertSame(first.receiptCodes, first.receiptCodes)
        org.junit.Assert.assertSame(first.receiptAliases, first.receiptAliases)
        org.junit.Assert.assertSame(first.byNormalizedName, first.byNormalizedName)
        val next = CatalogReadModel(emptyList(), listOf(item.copy(name = "Кефир"),
            item.copy(id = "removed", deleted = true)), emptyList(), emptyList(),
            emptyMap(), emptyList(), emptyList())
        assertNull(next.byNormalizedName[nameKeyOf(item.name)])
        assertEquals(item.id, next.byNormalizedName[nameKeyOf("Кефир")]?.single()?.id)
        assertEquals(item, first.byNormalizedName[nameKeyOf(item.name)]?.single())
        org.junit.Assert.assertNotSame(first.receiptCodes, next.receiptCodes)
    }
}
