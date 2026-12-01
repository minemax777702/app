package com.mok.buylist.cloud

import com.mok.buylist.data.CustomProduct
import com.mok.buylist.data.CustomProductBarcode
import com.mok.buylist.data.ShoppingStore
import com.mok.buylist.data.StoreProduct
import com.mok.buylist.sync.Snapshot
import com.mok.buylist.sync.SyncItem
import com.mok.buylist.sync.SyncUser
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CatalogProjectionPayloadTest {
    @Test fun projectsOnlyCatalogAndDoesNotReviveDeletedPrimaryCode() {
        val code = "4607078115610"
        val snapshot = Snapshot(
            users = listOf(SyncUser("private", "Private name", 1)),
            items = listOf(SyncItem("Private item", 1, 1, false, "private")),
            customProducts = listOf(CustomProduct("x", "Молоко", code, 1)),
            customProductBarcodes = listOf(CustomProductBarcode("x", code, 2, deleted = true)),
            stores = listOf(ShoppingStore("00000000-0000-0000-0000-000000000001", "Магазин", updatedAt = 3)),
            storeProducts = listOf(StoreProduct("00000000-0000-0000-0000-000000000001", "custom:x", 12300, 4))
        )
        val payload = catalogProjectionPayload(snapshot)
        assertEquals(setOf("products", "stores", "claims", "links"), payload.keys)
        assertFalse(payload.toString().contains("Private"))
        assertTrue(payload.getValue("claims").jsonArray.single().jsonObject.getValue("deleted").jsonPrimitive.boolean)
        assertEquals(12300L, payload.getValue("links").jsonArray.single().jsonObject.getValue("price_kopecks").jsonPrimitive.long)
    }
    @Test fun primaryCodeIsKeptWhenNoAliasExists() {
        val payload = catalogProjectionPayload(Snapshot(customProducts = listOf(CustomProduct("x", "Молоко", "4607078115610", 1))))
        assertEquals("4607078115610", payload.getValue("claims").jsonArray.single().jsonObject.getValue("code").jsonPrimitive.content)
    }

    @Test fun deltaContainsOnlyChangedRowsAndPreservesDeletionMarkers() {
        val product = CustomProduct("x", "Молоко", "4607078115610", 1)
        val other = CustomProduct("y", "Хлеб", "", 1)
        val before = Snapshot(customProducts = listOf(product, other),
            customProductBarcodes = listOf(CustomProductBarcode("x", product.barcode, 1)))
        val after = before.copy(customProducts = listOf(other, product.copy(name = "Молоко 1 л", updatedAt = 2)))
        val delta = catalogProjectionDelta(before, after)
        assertEquals(1, delta.getValue("products").jsonArray.size)
        assertEquals("custom:x", delta.getValue("products").jsonArray.single().jsonObject.getValue("product_key").jsonPrimitive.content)
        assertTrue(delta.getValue("claims").jsonArray.isEmpty())
        val removed = catalogProjectionDelta(before, before.copy(customProducts = listOf(other), customProductBarcodes = emptyList()))
        assertTrue(removed.getValue("products").jsonArray.single().jsonObject.getValue("deleted").jsonPrimitive.boolean)
        assertTrue(removed.getValue("claims").jsonArray.single().jsonObject.getValue("deleted").jsonPrimitive.boolean)
    }

    @Test fun unchangedCatalogAndPrivateListChangesProduceEmptyDelta() {
        val before = Snapshot(customProducts = listOf(CustomProduct("x", "Молоко", "", 1)))
        val after = before.copy(items = listOf(SyncItem("Private item", 1, 1, false, "private")))
        val delta = catalogProjectionDelta(before, after)
        assertTrue(delta.values.all { it.jsonArray.isEmpty() })
    }

    @Test fun priceUpdateTouchesOnlyTheStoreProductLink() {
        val before = Snapshot(storeProducts = listOf(StoreProduct("shop", "custom:x", 12300, 4)))
        val after = before.copy(storeProducts = listOf(StoreProduct("shop", "custom:x", 13000, 5)))
        val delta = catalogProjectionDelta(before, after)
        assertTrue(delta.getValue("products").jsonArray.isEmpty())
        assertEquals(13000L, delta.getValue("links").jsonArray.single().jsonObject.getValue("price_kopecks").jsonPrimitive.long)
    }
}
