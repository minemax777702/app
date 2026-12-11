package com.mok.buylist.data

import com.mok.buylist.sync.Snapshot
import com.mok.buylist.sync.SyncMerge
import org.junit.Assert.*
import org.junit.Test

class ProductMergePlanTest {
    private val code = "4607078115610"
    private val from = CustomProduct("old", "Молоко", code, 10)
    private val to = CustomProduct("new", "Молоко", "", 11)
    private val store = ShoppingStore("store", "Магазин", updatedAt = 1)
    private val original = Snapshot(customProducts = listOf(from, to), stores = listOf(store),
        storeProducts = listOf(StoreProduct(store.id, "custom:old", 10000, 20)))
    @Test fun movesCodeAndPriceAndPreventsLateResurrection() {
        val plan = planProductMerge(original, "custom:old", "custom:new", 30)
        assertTrue(plan.conflictNames.isEmpty())
        val result = SyncMerge.merge(plan.snapshot, original.copy(customProducts = listOf(from.copy(updatedAt = 99), to)))
        assertTrue(result.customProducts.single { it.id == "old" }.deleted)
        assertTrue(result.storeProducts.single { it.productKey == "custom:old" }.deleted)
        assertEquals(10000L, result.storeProducts.single { it.productKey == "custom:new" }.priceKopecks)
        assertTrue(result.customProductBarcodes.any { it.productId == "new" && it.code == code && !it.deleted })
        assertEquals("custom:new", sharedCatalogIdentities(emptyList(), result.customProducts, emptyList(),
            result.customProductBarcodes, catalogRedirects(result.tombs))["custom:old"])
    }
    @Test fun crossStoreMergeRetainsMagnitArticleAndBothStorePrices() {
        val magnit = CustomProduct(magnitCatalogId("123"), "Апельсины", updatedAt = 1, isWeighted = true)
        val lenta = StoredLentaProduct(7, "Апельсины, весовые", "", "", 13499, "", code, "", 0, "", 1, 1, true)
        val shop = ShoppingStore(stableStoreId("Магнит"), "Магнит", updatedAt = 1)
        val source = customKey(magnit.id)
        val target = "lenta:7"
        val snapshot = Snapshot(products = listOf(lenta), customProducts = listOf(magnit), stores = listOf(shop),
            storeProducts = listOf(StoreProduct(shop.id, source, 12999, 2), StoreProduct(lentaStoreId(), target, 13499, 2)))
        val plan = planProductMerge(snapshot, source, target, 30)
        assertTrue(plan.conflictNames.isEmpty())
        val result = plan.snapshot
        assertTrue(result.customProducts.single().deleted)
        assertEquals(12999L, result.storeProducts.single { it.productKey == target && it.storeId == shop.id }.priceKopecks)
        assertEquals(13499L, result.storeProducts.single { it.productKey == target && it.storeId == lentaStoreId() }.priceKopecks)
        assertEquals("123", magnitArticleForProduct(target, catalogRedirects(result.tombs)))
        assertEquals(target, catalogRedirects(result.tombs)[source])
        assertEquals(snapshot.archives, result.archives)
        assertEquals(snapshot.items, result.items)
        val stale = SyncMerge.merge(result, snapshot.copy(customProducts = listOf(magnit.copy(updatedAt = 99))))
        assertTrue(stale.customProducts.single().deleted)
    }

    @Test fun conflictKeepsAllOriginalData() {
        val different = original.copy(customProducts = listOf(from, to.copy(barcode = "4607078115627")))
        val plan = planProductMerge(different, "custom:old", "custom:new", 30)
        assertTrue(plan.conflictNames.isNotEmpty())
        assertEquals(different, plan.snapshot)
    }
    @Test fun redirectChainsAndCycles() {
        val first = catalogRedirect("custom:a", "custom:b", 1)
        val second = catalogRedirect("custom:b", "custom:c", 2)
        assertEquals("custom:c", catalogRedirects(listOf(first, second))["custom:a"])
        assertTrue(catalogRedirects(listOf(first, catalogRedirect("custom:b", "custom:a", 3))).isEmpty())
    }

    @Test fun conflictingTargetBlocksEveryIncomingChainWithoutDeletingCards() {
        val redirects = listOf(
            catalogRedirect("custom:old", "custom:new", 1),
            catalogRedirect("custom:new", "custom:first", 2),
            catalogRedirect("custom:new", "custom:second", 3),
            catalogRedirect("custom:upstream", "custom:old", 4),
            catalogRedirect("custom:independent", "custom:other", 5),
        )
        val expected = mapOf("custom:independent" to "custom:other")
        assertEquals(expected, catalogRedirects(redirects))
        assertEquals(expected, catalogRedirects(redirects.reversed()))
        val snapshot = original.copy(tombs = redirects)
        val protected = enforceCatalogRedirects(snapshot)
        assertEquals(snapshot.customProducts, protected.customProducts)
        assertEquals(snapshot.storeProducts, protected.storeProducts)
        assertEquals(snapshot.tombs, protected.tombs)
    }

    @Test fun invalidRedirectCannotBecomeATerminalIdentity() {
        val incoming = catalogRedirect("custom:old", "custom:new", 1)
        val invalid = com.mok.buylist.sync.SyncTomb(
            com.mok.buylist.sync.TombKind.PRODUCT, "catalog-redirect:custom:new>store:shop", 2)
        assertTrue(catalogRedirects(listOf(incoming, invalid)).isEmpty())
        val valid = catalogRedirect("custom:new", "lenta:7", 3)
        assertTrue(catalogRedirects(listOf(incoming, invalid, valid)).isEmpty())
        assertEquals("lenta:7", catalogRedirects(listOf(incoming, valid, valid))["custom:old"])
    }

    @Test fun ambiguousStoreRedirectDoesNotRetireIncomingMemberships() {
        val redirects = listOf(
            catalogRedirect("store:store", "store:next", 1),
            catalogRedirect("store:next", "store:a", 2),
            catalogRedirect("store:next", "store:b", 3),
        )
        val snapshot = original.copy(tombs = redirects)
        assertTrue(catalogRedirects(redirects).isEmpty())
        assertEquals(snapshot, enforceCatalogRedirects(snapshot))
    }

    @Test fun serverLedgerWinsConflictingLocalMarkerAndLateLegacyWrite() {
        val server = listOf(catalogRedirect("custom:old", "custom:new", 30))
        val stale = original.copy(tombs = listOf(catalogRedirect("custom:old", "custom:other", 100)),
            customProducts = listOf(from.copy(updatedAt = 120), to))
        val restored = withServerCatalogRedirects(stale, server)
        assertEquals("custom:new", catalogRedirects(restored.tombs)["custom:old"])
        assertTrue(restored.customProducts.single { it.id == "old" }.deleted)
        assertTrue(restored.storeProducts.single().deleted)
        assertEquals(restored, withServerCatalogRedirects(restored, server))
    }

    @Test fun legacyRedirectWithoutServerEntryIsPreserved() {
        val legacy = catalogRedirect("store:old", "store:new", 10)
        val server = listOf(catalogRedirect("custom:old", "custom:new", 30))
        val restored = withServerCatalogRedirects(original.copy(tombs = listOf(legacy)), server)
        assertEquals("store:new", catalogRedirects(restored.tombs)["store:old"])
        assertEquals("custom:new", catalogRedirects(restored.tombs)["custom:old"])
    }
}
