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
