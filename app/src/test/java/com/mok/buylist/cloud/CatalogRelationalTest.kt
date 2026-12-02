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
        assertTrue(relational.isRowsV2)
        assertEquals("", relational.payload)
        assertEquals(source, relational.snapshot())
        val unchanged = buildJsonObject {
            put("mode", "unchanged_v2"); put("revision", 4); put("digest", relational.digest)
        }
        assertEquals(relational, acceptCatalogRowsV2(relational, unchanged))
        assertTrue(runCatching { acceptCatalogRowsV2(null, unchanged) }.isFailure)
        assertTrue(runCatching { acceptCatalogRowsV2(null, JsonObject(rowResponse +
            ("rows_text" to JsonPrimitive("{}")))) }.isFailure)
        val expected = CatalogRemote(4, encodeCatalogWire(source))
        val response = buildJsonObject { put("mode", "rows"); put("revision", 4); put("digest", expected.digest); put("rows", rows) }
        assertEquals(expected, acceptCatalogFeed(null, response))
        assertTrue(runCatching { acceptCatalogFeed(null, JsonObject(response + ("digest" to JsonPrimitive("bad")))) }.isFailure)
        val text = rows.toString()
        val repaired = JsonObject(response + mapOf(
            "digest" to JsonPrimitive("00000000000000000000000000000000"),
            "repair_rows_text" to JsonPrimitive(text),
            "repair_rows_digest" to JsonPrimitive(catalogPayloadDigest(text))
        ))
        val restored = acceptCatalogFeed(null, repaired)
        assertTrue(restored.requiresCanonicalRewrite)
        assertEquals(source, decodeCatalogWire(restored.payload))
        assertTrue(runCatching { acceptCatalogFeed(null, JsonObject(repaired +
            ("repair_rows_digest" to JsonPrimitive("bad")))) }.isFailure)
        val changedText = "{}"
        assertTrue(runCatching { acceptCatalogFeed(null, JsonObject(repaired + mapOf(
            "repair_rows_text" to JsonPrimitive(changedText),
            "repair_rows_digest" to JsonPrimitive(catalogPayloadDigest(changedText))
        ))) }.isFailure)
    }
    @Test fun oldCacheSurvivesUpgradeAndTransitionsToRowsV2() {
        val payload = encodeCatalogWire(source)
        val oldCache = buildJsonObject {
            put("revision", 3)
            put("payload", payload)
            put("digest", catalogPayloadDigest(payload))
        }.toString()
        val legacy = decodeCatalogBaseline(oldCache)
        assertFalse(legacy.isRowsV2)
        assertEquals(source, legacy.snapshot())
        assertEquals(legacy, decodeCatalogBaseline(encodeCatalogBaseline(legacy)))

        val raw = catalogProjectionPayload(source)
        val product = raw.getValue("products").jsonArray.single().jsonObject
        val rows = JsonObject(raw + mapOf(
            "products" to JsonArray(listOf(JsonObject(product +
                ("primary_code" to JsonPrimitive("4607078115610"))))),
            "claims" to JsonArray(raw.getValue("claims").jsonArray.filter {
                it.jsonObject.getValue("code").jsonPrimitive.content == "4607078115627"
            }),
            "tombs" to JsonArray(listOf(buildJsonObject { put("entity_key", "123"); put("at_ms", 12) }))
        )).toString()
        val v2 = acceptCatalogRowsV2(legacy.takeIf { it.isRowsV2 }, buildJsonObject {
            put("mode", "rows_v2")
            put("revision", 4)
            put("digest", catalogPayloadDigest(rows))
            put("rows_text", rows)
        })
        val restored = decodeCatalogBaseline(encodeCatalogBaseline(v2))
        assertTrue(restored.isRowsV2)
        assertEquals(source, restored.snapshot())
        assertEquals(v2, restored)
        val unchanged = buildJsonObject {
            put("mode", "unchanged_v2"); put("revision", 4); put("digest", restored.digest)
        }
        assertEquals(restored, acceptCatalogRowsV2(restored, unchanged))
        assertTrue(runCatching { acceptCatalogRowsV2(legacy, unchanged) }.isFailure)
        val corrupt = Json.parseToJsonElement(oldCache).jsonObject
        assertTrue(runCatching { decodeCatalogBaseline(JsonObject(corrupt +
            ("digest" to JsonPrimitive("bad"))).toString()) }.isFailure)
        assertTrue(runCatching { decodeCatalogBaseline(JsonObject(corrupt -
            "payload").toString()) }.isFailure)
        assertTrue(runCatching { decodeCatalogBaseline(JsonObject(corrupt +
            ("rows_text" to JsonPrimitive(rows))).toString()) }.isFailure)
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
