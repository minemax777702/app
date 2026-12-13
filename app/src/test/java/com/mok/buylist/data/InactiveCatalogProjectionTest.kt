package com.mok.buylist.data

import com.mok.buylist.sync.SharedCatalog
import com.mok.buylist.sync.Snapshot
import com.mok.buylist.sync.SyncItem
import com.mok.buylist.sync.SyncTomb
import com.mok.buylist.sync.TombKind
import org.junit.Assert.*
import org.junit.Test

class InactiveCatalogProjectionTest {
    private val referenced = CustomProduct("referenced", "Хлеб", "", 100L)
    private val redundant = CustomProduct("redundant", "Молоко", "", 100L)
    private val store = ShoppingStore("store", "Магазин", updatedAt = 100L)
    private val source = Snapshot(
        customProducts = listOf(referenced, redundant),
        stores = listOf(store),
        customProductBarcodes = listOf(CustomProductBarcode(referenced.id, "4607078115610", 100),
            CustomProductBarcode(redundant.id, "4607078115627", 100)),
        storeProducts = listOf(StoreProduct(store.id, customKey(referenced.id), 100, 100),
            StoreProduct(store.id, customKey(redundant.id), 200, 100)),
        items = listOf(SyncItem("Хлеб", 10, 100, false, "buyer", customProductId = referenced.id)),
        tombs = listOf(SyncTomb(TombKind.PRODUCT, "999", 100)),
    )

    @Test fun removesOnlyRedundantCardsAndRestoresFullCatalogWithoutResurrection() {
        val durable = SharedCatalog.merge(source, source)
        val compact = checkNotNull(inactiveCatalogProjection(source, durable, emptyList()))
        assertEquals(listOf(referenced), compact.customProducts)
        assertEquals(listOf(store), compact.stores)
        assertEquals(listOf(referenced.id), compact.customProductBarcodes.map { it.productId })
        assertEquals(listOf(customKey(referenced.id)), compact.storeProducts.map { it.productKey })
        assertEquals(source.tombs, compact.tombs)
        assertTrue(compact.items.isEmpty())
        assertEquals(durable, SharedCatalog.merge(durable, compact))
    }

    @Test fun refusesToRemoveNewerLocalEditNotYetDurable() {
        val durable = SharedCatalog.merge(source, source)
        val newer = source.copy(customProducts = listOf(referenced,
            redundant.copy(name = "Молоко новое", updatedAt = 200L)))
        assertNull(inactiveCatalogProjection(newer, durable, emptyList()))
    }

    @Test fun preservesLocalProviderPriceContext() {
        val priced = StoredLentaProduct(42, "Молоко", "", "1 л", 9900L,
            "card", "4607078115610", "local address", 50, "locc", 100, 110, false)
        val withPrice = source.copy(products = listOf(priced))
        val durable = SharedCatalog.merge(withPrice, withPrice)
        val compact = checkNotNull(inactiveCatalogProjection(withPrice, durable, emptyList()))
        assertEquals(listOf(priced), compact.products)
        assertEquals(durable, SharedCatalog.merge(durable, compact))
    }
}
