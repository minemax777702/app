package com.mok.buylist.data

import com.mok.buylist.sync.Snapshot
import org.junit.Assert.*
import org.junit.Test

class StoreMergePlanTest {
    private val source = ShoppingStore("from", "КБ", updatedAt = 10)
    private val target = ShoppingStore("to", "Красное & Белое", updatedAt = 11)
    private val product = CustomProduct("milk", "Молоко", "", 3)
    private val link = StoreProduct(source.id, customKey(product.id), 11900, 20)
    private val catalog = Snapshot(stores = listOf(source, target), customProducts = listOf(product), storeProducts = listOf(link))

    @Test fun movesAssociationAndPreservesHistoryIdentity() {
        val result = planStoreMerge(catalog, source.id, target.id, 30)
        assertTrue(result.conflictNames.isEmpty())
        assertEquals(1, result.movedProducts)
        assertTrue(result.snapshot.stores.single { it.id == source.id }.deleted)
        assertTrue(result.snapshot.storeProducts.single { it.storeId == source.id }.deleted)
        assertEquals(11900L, result.snapshot.storeProducts.single { it.storeId == target.id }.priceKopecks)
        assertEquals(catalog.customProducts, result.snapshot.customProducts)
    }

    @Test fun conflictsDoNotModifySnapshot() {
        val withConflict = catalog.copy(storeProducts = listOf(link, link.copy(storeId = target.id, priceKopecks = 12900)))
        val result = planStoreMerge(withConflict, source.id, target.id, 30)
        assertEquals(listOf("Молоко"), result.conflictNames)
        assertEquals(withConflict, result.snapshot)
    }
}
