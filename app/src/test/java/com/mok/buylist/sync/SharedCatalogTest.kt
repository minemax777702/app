package com.mok.buylist.sync

import com.mok.buylist.data.CustomProduct
import com.mok.buylist.data.CustomProductBarcode
import com.mok.buylist.data.ShoppingStore
import com.mok.buylist.data.StoredLentaProduct
import com.mok.buylist.data.StoredProductBarcode
import com.mok.buylist.data.StoredReceipt
import com.mok.buylist.data.StoredReceiptLink
import com.mok.buylist.data.StoreProduct
import org.junit.Assert.*
import org.junit.Test

class SharedCatalogTest {
    private val lenta = StoredLentaProduct(42, "Молоко", "image", "1 л", 9900L,
        "card", "4607078115610", "private address", 50, "locc", 100, 110, false)
    private val custom = CustomProduct("custom-id", "Хлеб", "", 100L)
    private val store = ShoppingStore("store-id", "Магазин", updatedAt = 100L)

    @Test fun onlyCatalogDataCanCrossTheAccountBoundary() {
        val private = Snapshot(
            users = listOf(SyncUser("buyer", "Private name", 100)),
            items = listOf(SyncItem("Private item", 10, 100, false, "buyer")),
            history = listOf(SyncHistory("Private search", 1, 100)),
            hidden = listOf(SyncHidden("Private hidden", 100)),
            archives = listOf(SyncArchive("private-archive", 100, listOf("private purchase"),
                listOf("buyer"), 10, 1)),
            receipts = listOf(StoredReceipt("receipt", "private-archive", store.id, "private JSON", 100)),
            receiptLinks = listOf(StoredReceiptLink("receipt", 0, "private-event", 100)),
            products = listOf(lenta),
            productBarcodes = listOf(StoredProductBarcode(lenta.id, lenta.ean)),
            customProducts = listOf(custom),
            stores = listOf(store),
            customProductBarcodes = listOf(CustomProductBarcode(custom.id, "4607078115627", 100)),
            storeProducts = listOf(StoreProduct(store.id, "custom:${custom.id}", 11000, 100)),
            tombs = listOf(SyncTomb(TombKind.ITEM, "private-item", 100),
                SyncTomb(TombKind.ARCHIVE, "private-archive", 100), SyncTomb(TombKind.PRODUCT, "999", 100)),
        )
        val clean = SharedCatalog.only(private)
        assertEquals(Snapshot(), clean.copy(products = emptyList(), productBarcodes = emptyList(),
            customProducts = emptyList(), stores = emptyList(), customProductBarcodes = emptyList(),
            storeProducts = emptyList(), tombs = emptyList()))
        assertEquals(listOf(SyncTomb(TombKind.PRODUCT, "999", 100)), clean.tombs)
        assertEquals("", clean.products.single().address)
        assertEquals(0L, clean.products.single().storeId)
        assertNull(clean.products.single().priceKopecks)
        assertEquals(private.storeProducts, clean.storeProducts)
        assertEquals(clean, SyncCodec.decode(SyncCodec.encode(clean)))
    }

    @Test fun offlineCatalogChangesMergeAndDeleteWithoutResurrection() {
        val first = Snapshot(products = listOf(lenta), customProducts = listOf(custom))
        val second = Snapshot(customProducts = listOf(custom.copy(updatedAt = 300, deleted = true)),
            tombs = listOf(SyncTomb(TombKind.PRODUCT, lenta.id.toString(), 400)))
        val merged = SharedCatalog.merge(first, second)
        assertTrue(merged.products.isEmpty())
        assertTrue(merged.customProducts.single().deleted)
        assertEquals(merged, SharedCatalog.merge(first, merged))
        assertEquals(merged, SharedCatalog.merge(second, first))
    }

    @Test fun concurrentOfflineEditsConvergeAfterRevisionRetry() {
        val link = StoreProduct(store.id, "custom:${custom.id}", 100, 100)
        val base = Snapshot(customProducts = listOf(custom), stores = listOf(store), storeProducts = listOf(link))
        val a = base.copy(customProducts = listOf(custom.copy(name = "Новое название", updatedAt = 200)),
            storeProducts = listOf(link.copy(priceKopecks = 200, updatedAt = 200)))
        val b = base.copy(customProducts = listOf(custom.copy(name = "Старое изменение", updatedAt = 150)),
            storeProducts = listOf(link.copy(priceKopecks = 300, updatedAt = 300)),
            stores = listOf(store.copy(name = "Новый магазин", updatedAt = 250)))
        val merged = SharedCatalog.merge(SharedCatalog.merge(base, a), b)
        assertEquals(merged, SharedCatalog.merge(SharedCatalog.merge(base, b), a))
        assertEquals(merged, SharedCatalog.merge(merged, a))
        assertEquals(merged, SharedCatalog.merge(merged, b))
        assertEquals("Новое название", merged.customProducts.single().name)
        assertEquals("Новый магазин", merged.stores.single().name)
        assertEquals(300L, merged.storeProducts.single().priceKopecks)
        val deleted = b.copy(customProducts = listOf(custom.copy(deleted = true, updatedAt = 400)))
        assertTrue(SharedCatalog.merge(merged, deleted).customProducts.single().deleted)
        assertTrue(SharedCatalog.merge(SharedCatalog.merge(merged, deleted), a).customProducts.single().deleted)
    }

    @Test fun preservesLocalLentaPriceAndAddsNewProductsWithoutForeignAddress() {
        val remote = Snapshot(products = listOf(lenta.copy(name = "Молоко обновлено", updatedAt = 200),
            lenta.copy(id = 43, address = "another address")))
        val clean = SharedCatalog.merge(Snapshot(products = listOf(lenta)), remote)
        val local = SharedCatalog.withLocalPrices(clean, Snapshot(products = listOf(lenta)))
        val known = local.products.single { it.id == 42L }
        assertEquals("Молоко обновлено", known.name)
        assertEquals(lenta.priceKopecks, known.priceKopecks)
        assertEquals(lenta.address, known.address)
        assertEquals("", local.products.single { it.id == 43L }.address)
        assertNull(local.products.single { it.id == 43L }.priceKopecks)
    }

    @Test fun oldSupplierTemplateAndDeletedProductLinkDoNotReturn() {
        val invalid = "2406601000000"
        val valid = "2406601005365"
        val carrot = lenta.copy(id = 303639, name = "Морковь", ean = invalid, isWeighted = true)
        val orphan = StoreProduct(store.id, "lenta:135324", null, 10)
        val priced = orphan.copy(priceKopecks = 100)
        val unknown = orphan.copy(productKey = "lenta:999")
        val stale = Snapshot(products = listOf(carrot),
            productBarcodes = listOf(StoredProductBarcode(carrot.id, invalid), StoredProductBarcode(carrot.id, valid)),
            storeProducts = listOf(orphan, unknown), tombs = listOf(SyncTomb(TombKind.PRODUCT, "135324", 20)))
        val clean = SharedCatalog.merge(Snapshot(), stale)
        assertEquals("", clean.products.single().ean)
        assertEquals(listOf(valid), clean.productBarcodes.map { it.code })
        assertEquals(listOf(unknown), clean.storeProducts)
        assertEquals(clean, SharedCatalog.merge(clean, stale))
        assertEquals(listOf(priced), SharedCatalog.merge(Snapshot(), stale.copy(storeProducts = listOf(priced))).storeProducts)
        val restored = carrot.copy(id = 135324, ean = valid, updatedAt = 30)
        assertEquals(listOf(orphan), SharedCatalog.merge(Snapshot(), stale.copy(products = listOf(restored), storeProducts = listOf(orphan))).storeProducts)
    }
}
