package com.mok.buylist.cloud

import com.mok.buylist.data.*
import com.mok.buylist.sync.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CatalogRelationalTest {
    private val source = Snapshot(
        customProducts = listOf(CustomProduct("x", "Молоко", "4607078115610", 10)),
        stores = listOf(ShoppingStore("00000000-0000-0000-0000-000000000001", "Магазин", updatedAt = 2)),
        customProductBarcodes = listOf(CustomProductBarcode("x", "4607078115627", 9, true)),
        storeProducts = listOf(StoreProduct("00000000-0000-0000-0000-000000000001", "custom:x", 100, 8)),
        tombs = listOf(SyncTomb(TombKind.PRODUCT, "123", 12))
    )
    @Test fun metadataDistinguishesPrimaryCodeFromExplicitClaim() {
        val meta = catalogWireMetadata(source)
        assertEquals("4607078115610", meta.getValue("products").jsonArray.single().jsonObject.getValue("primary_code").jsonPrimitive.content)
        assertEquals("4607078115627", meta.getValue("claims").jsonArray.single().jsonObject.getValue("code").jsonPrimitive.content)
        val delta = catalogWireMetadataDelta(source, source.copy(customProductBarcodes = emptyList()))
        assertFalse(delta.getValue("claims").jsonArray.single().jsonObject.getValue("present").jsonPrimitive.boolean)
    }
    @Test fun normalizedRowsReconstructExactPayload() {
        val raw = catalogProjectionPayload(source)
        val p = raw.getValue("products").jsonArray.single().jsonObject
        val claims = raw.getValue("claims").jsonArray.filter { it.jsonObject.getValue("code").jsonPrimitive.content == "4607078115627" }
        val rows = JsonObject(raw + mapOf(
            "products" to JsonArray(listOf(JsonObject(p + ("primary_code" to JsonPrimitive("4607078115610"))))),
            "claims" to JsonArray(claims),
            "tombs" to JsonArray(listOf(buildJsonObject { put("entity_key", "123"); put("at_ms", 12) }))
        ))
        assertEquals(source, decodeRelationalCatalog(rows))
        val expected = CatalogRemote(4, encodeCatalogWire(source))
        val response = buildJsonObject { put("mode", "rows"); put("revision", 4); put("digest", expected.digest); put("rows", rows) }
        assertEquals(expected, acceptCatalogFeed(null, response))
        assertTrue(runCatching { acceptCatalogFeed(null, JsonObject(response + ("digest" to JsonPrimitive("bad")))) }.isFailure)
    }
}
