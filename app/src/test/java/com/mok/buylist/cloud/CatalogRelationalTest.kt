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
        val rowText = rows.toString()
        val rowResponse = buildJsonObject {
            put("mode", "rows_v2"); put("revision", 4)
            put("digest", catalogPayloadDigest(rowText)); put("rows_text", rowText)
        }
        val relational = acceptCatalogRowsV2(null, rowResponse)
        assertEquals(source, relational.snapshot())
        val unchanged = buildJsonObject {
            put("mode", "unchanged_v2"); put("revision", 4); put("digest", relational.digest)
        }
        assertEquals(relational, acceptCatalogRowsV2(relational, unchanged))
        assertTrue(runCatching { acceptCatalogRowsV2(null, unchanged) }.isFailure)
        assertTrue(runCatching { acceptCatalogRowsV2(null, JsonObject(rowResponse +
            ("rows_text" to JsonPrimitive("{}")))) }.isFailure)
    }
    @Test fun legacyCacheIsDiscardedAndV2IsVerified() {
        val legacy = buildJsonObject { put("revision", 3); put("payload", "old"); put("digest", catalogPayloadDigest("old")) }
        assertTrue(runCatching { decodeCatalogBaseline(legacy.toString()) }.isFailure)
        val text = """{"links": [], "tombs": [], "claims": [], "stores": [], "products": []}"""
        val v2 = CatalogRemote(4, text)
        assertEquals(v2, decodeCatalogBaseline(encodeCatalogBaseline(v2)))
        val corrupt = Json.parseToJsonElement(encodeCatalogBaseline(v2)).jsonObject
        assertTrue(runCatching { decodeCatalogBaseline(JsonObject(corrupt + ("digest" to JsonPrimitive("bad"))).toString()) }.isFailure)
        assertTrue(runCatching { decodeCatalogBaseline(JsonObject(corrupt + ("payload" to JsonPrimitive("old"))).toString()) }.isFailure)
    }

    @Test fun incrementalRowsPreserveExactTextAndRejectCorruption() {
        val a = """{"name": "Молоко \"А\"", "product_key": "custom:x", "primary_code": "", "updated_at_ms": 10, "deleted": false, "weighted": false, "image": "", "pack": "", "estimated_price_kopecks": null}"""
        val b = a.replace("Молоко", "Кефир 🥛")
        val c = a.replace("custom:x", "custom:y").replace("Молоко", "Сок")
        fun text(vararg rows: String) = "{\"links\": [], \"tombs\": [], \"claims\": [], \"stores\": [], \"products\": " +
            rows.joinToString(", ", "[", "]") + "}"
        fun full(revision: Long, content: String) = buildJsonObject {
            put("mode", "rows_v2"); put("revision", revision)
            put("digest", catalogPayloadDigest(content)); put("rows_text", content)
        }
        val before = acceptCatalogRowsV2(null, full(10, text(a, c)))
        val manifest = requireNotNull(catalogRowsManifest(before))
        assertEquals(listOf(catalogPayloadDigest(a), catalogPayloadDigest(c)),
            manifest.getValue("products").jsonArray.map { it.jsonPrimitive.content })
        val afterText = text(b)
        val delta = buildJsonObject {
            put("mode", "delta_v2"); put("revision", 12)
            put("base_revision", before.revision); put("base_digest", before.digest)
            put("digest", catalogPayloadDigest(afterText))
            put("sections", buildJsonObject {
                put("products", buildJsonObject {
                    put("order", JsonArray(listOf(JsonPrimitive(catalogPayloadDigest(b)))))
                    put("rows", buildJsonObject { put(catalogPayloadDigest(b), b) })
                })
            })
        }
        val restored = acceptCatalogRowsV2(before, delta)
        assertEquals(acceptCatalogRowsV2(null, full(12, afterText)), restored)
        assertEquals(afterText, restored.rowsText)
        assertEquals(restored, decodeCatalogBaseline(encodeCatalogBaseline(restored)))
        assertTrue(runCatching { acceptCatalogRowsV2(null, delta) }.isFailure)
        assertTrue(runCatching { acceptCatalogRowsV2(before, JsonObject(delta +
            ("base_revision" to JsonPrimitive(9)))) }.isFailure)
        assertTrue(runCatching { acceptCatalogRowsV2(before, JsonObject(delta +
            ("digest" to JsonPrimitive("0".repeat(32))))) }.isFailure)
        assertTrue(runCatching { acceptCatalogRowsV2(before, JsonObject(delta +
            ("sections" to buildJsonObject { put("products", buildJsonObject {
                put("order", JsonArray(listOf(JsonPrimitive(catalogPayloadDigest(b)))))
                put("rows", buildJsonObject { put(catalogPayloadDigest(b), c) })
            }) }))) }.isFailure)
    }

}
