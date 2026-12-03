package com.mok.buylist.data

import com.mok.buylist.sync.Snapshot
import org.junit.Assert.*
import org.junit.Test

class CatalogAdminPriceTest {
    private val product = StoredLentaProduct(42, "Апельсины", "", "", null,
        "", "", "", 0, "lo", 0, 100, true)
    private val offer = product.copy(priceKopecks = 12999, address = "selected", channel = "locc")
    private val store = ShoppingStore("shop", "Магазин", updatedAt = 100)

    @Test fun currentLocalOfferIsUsedWithoutChangingSharedCatalog() {
        val shared = Snapshot(products = listOf(product))
        val local = Snapshot(products = listOf(offer))
        assertEquals(12999L, catalogAdminProducts(shared, emptyMap(), local, "selected").single().priceKopecks)
        assertNull(catalogAdminProducts(shared, emptyMap(), local, "other").single().priceKopecks)
        assertNull(catalogAdminProducts(shared, emptyMap(), Snapshot(products = listOf(offer.copy(isWeighted = false))), "selected").single().priceKopecks)
        assertNull(shared.products.single().priceKopecks)
    }

    @Test fun storePriceOverridesLocalLentaOfferAndUnknownIsNotZero() {
        val shared = Snapshot(products = listOf(product), stores = listOf(store),
            storeProducts = listOf(StoreProduct(lentaStoreId(), "lenta:42", 15999, 200)))
        assertEquals(15999L, catalogAdminProducts(shared, emptyMap(), Snapshot(products = listOf(offer)), "selected").single().priceKopecks)
        assertNull(catalogAdminProducts(Snapshot(products = listOf(product)), emptyMap()).single().priceKopecks)
    }
}
