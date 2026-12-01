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
}
