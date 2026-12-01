package com.mok.buylist.cloud

import com.mok.buylist.data.*
import com.mok.buylist.sync.*
import kotlinx.serialization.json.*

private val sections = listOf("products", "stores", "claims", "links", "tombs")

/** Metadata is limited to the information not recoverable from the business tables. */
internal fun catalogWireMetadata(source: Snapshot): JsonObject {
    val s = SharedCatalog.only(source)
    return buildJsonObject {
        put("products", buildJsonArray {
            s.products.forEach { p -> add(buildJsonObject {
                put("product_key", "lenta:${p.id}"); put("primary_code", p.ean); put("present", true)
            }) }
            s.customProducts.forEach { p -> add(buildJsonObject {
                put("product_key", "custom:${p.id}"); put("primary_code", p.barcode); put("present", true)
            }) }
        })
        put("stores", buildJsonArray {
            s.stores.forEach { p -> add(buildJsonObject { put("store_id", p.id); put("present", true) }) }
        })
        put("claims", buildJsonArray {
            s.productBarcodes.forEach { p -> add(buildJsonObject {
                put("product_key", "lenta:${p.productId}"); put("code", p.code); put("present", true)
            }) }
            s.customProductBarcodes.forEach { p -> add(buildJsonObject {
                put("product_key", "custom:${p.productId}"); put("code", p.code); put("present", true)
            }) }
        })
        put("links", buildJsonArray {
            s.storeProducts.forEach { p -> add(buildJsonObject {
                put("store_id", p.storeId); put("product_key", p.productKey); put("present", true); put("deleted", p.deleted)
            }) }
        })
        put("tombs", buildJsonArray {
            s.tombs.forEach { p -> add(buildJsonObject {
                put("entity_key", p.key); put("at_ms", p.at); put("present", true)
            }) }
        })
    }
}

internal fun catalogWireMetadataDelta(before: Snapshot, after: Snapshot): JsonObject {
    val a = catalogWireMetadata(before)
    val b = catalogWireMetadata(after)
    fun key(section: String, row: JsonObject): List<String> = when (section) {
        "products" -> listOf(row.getValue("product_key").jsonPrimitive.content)
        "stores" -> listOf(row.getValue("store_id").jsonPrimitive.content)
        "claims" -> listOf(row.getValue("product_key").jsonPrimitive.content, row.getValue("code").jsonPrimitive.content)
        "links" -> listOf(row.getValue("store_id").jsonPrimitive.content, row.getValue("product_key").jsonPrimitive.content)
        "tombs" -> listOf(row.getValue("entity_key").jsonPrimitive.content)
        else -> error("Unknown metadata section")
    }
    fun index(section: String, obj: JsonObject) = obj.getValue(section).jsonArray.map { it.jsonObject }.associateBy { key(section, it) }
    return buildJsonObject {
        sections.forEach { section ->
            val old = index(section, a); val next = index(section, b)
            put(section, buildJsonArray {
                next.forEach { (k, row) -> if (old[k] != row) add(row) }
                old.forEach { (k, row) -> if (k !in next) add(JsonObject(row + ("present" to JsonPrimitive(false)))) }
            })
        }
    }
}

/** Rebuild exact shared state from relational rows, never from private list data.
 * The caller checks the digest before this state can reach Room.
 */
internal fun decodeRelationalCatalog(rows: JsonObject): Snapshot {
    fun section(name: String) = rows.getValue(name).jsonArray.map { it.jsonObject }
    fun JsonObject.str(name: String) = getValue(name).jsonPrimitive.content
    fun JsonObject.num(name: String) = getValue(name).jsonPrimitive.long
    fun JsonObject.optionalNum(name: String) = getValue(name).jsonPrimitive.longOrNull
    fun JsonObject.flag(name: String) = getValue(name).jsonPrimitive.boolean
    fun JsonObject.key() = str("product_key")
    fun JsonObject.at() = num("updated_at_ms")
    val products = section("products")
    require(products.all { it.key().startsWith("lenta:") || it.key().startsWith("custom:") })
    val claims = section("claims")
    require(claims.all { it.key().startsWith("lenta:") || it.key().startsWith("custom:") })
    return Snapshot(
        products = products.filter { it.key().startsWith("lenta:") }.map { p ->
            require(!p.flag("deleted"))
            StoredLentaProduct(p.key().removePrefix("lenta:").toLong(), p.str("name"), p.str("image"),
                p.str("pack"), null, "", p.str("primary_code"), "", 0L, "lo", 0L, p.at(),
                p.getValue("weighted").jsonPrimitive.booleanOrNull)
        }.sortedBy { it.id.toString() },
        customProducts = products.filter { it.key().startsWith("custom:") }.map { p ->
            CustomProduct(p.key().removePrefix("custom:"), p.str("name"), p.str("primary_code"),
                p.at(), p.flag("deleted"), p.optionalNum("estimated_price_kopecks"), p.flag("weighted"))
        }.sortedBy { it.id },
        stores = section("stores").map { p ->
            ShoppingStore(p.str("store_id"), p.str("name"), p.str("name_key"), p.at(), p.flag("deleted"))
        }.sortedBy { it.id },
        productBarcodes = claims.filter { it.key().startsWith("lenta:") }.map { p ->
            StoredProductBarcode(p.key().removePrefix("lenta:").toLong(), p.str("code"), p.at(), p.flag("deleted"))
        }.sortedWith(compareBy<StoredProductBarcode> { it.productId }.thenBy { it.code }),
        customProductBarcodes = claims.filter { it.key().startsWith("custom:") }.map { p ->
            CustomProductBarcode(p.key().removePrefix("custom:"), p.str("code"), p.at(), p.flag("deleted"))
        }.sortedWith(compareBy<CustomProductBarcode> { it.productId }.thenBy { it.code }),
        storeProducts = section("links").map { p ->
            StoreProduct(p.str("store_id"), p.key(), p.optionalNum("price_kopecks"), p.at(), p.flag("deleted"))
        }.sortedWith(compareBy<StoreProduct> { it.storeId }.thenBy { it.productKey }),
        tombs = section("tombs").map { p -> SyncTomb(TombKind.PRODUCT, p.str("entity_key"), p.num("at_ms")) }.sortedBy { it.key },
    )
}

internal data class CatalogCutoverIssue(val type: String, val key: String)
internal data class CatalogCutoverReport(val metadataCurrent: Boolean, val issues: List<CatalogCutoverIssue>, val verified: Boolean) {
    companion object {
        fun fromJson(row: JsonObject, verified: Boolean) = CatalogCutoverReport(
            row.getValue("metadata_current").jsonPrimitive.boolean,
            row.getValue("issues").jsonArray.map {
                val issue = it.jsonObject
                CatalogCutoverIssue(issue.getValue("type").jsonPrimitive.content, issue.getValue("key").jsonPrimitive.content)
            }, verified)
    }
}
