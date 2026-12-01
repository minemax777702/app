package com.mok.buylist.cloud

import com.mok.buylist.sync.SharedCatalog
import com.mok.buylist.sync.Snapshot
import kotlinx.serialization.json.*

internal data class CatalogProjectionStatus(
    val revision: Long, val importedRevision: Long?, val current: Boolean,
    val products: Long, val stores: Long, val gtins: Long, val links: Long,
    val prices: Long, val issues: Long,
) {
    companion object {
        fun fromJson(row: JsonObject): CatalogProjectionStatus {
            fun number(key: String) = row.getValue(key).jsonPrimitive.long
            return CatalogProjectionStatus(number("revision"), row["imported_revision"]?.jsonPrimitive?.longOrNull,
                row.getValue("current").jsonPrimitive.boolean, number("products"), number("stores"), number("gtins"),
                number("links"), number("prices"), number("issues"))
        }
    }
}

/** Explicit allowlist, separate from the private list and receipt synchronization protocol. */
internal fun catalogProjectionPayload(source: Snapshot): JsonObject {
    val snapshot = SharedCatalog.only(source)
    data class Claim(val key: String, val code: String, val at: Long, val deleted: Boolean)
    val claims = linkedMapOf<Pair<String, String>, Claim>()
    fun claim(key: String, code: String, at: Long, deleted: Boolean) {
        claims[key to code] = Claim(key, code, at, deleted)
    }
    snapshot.productBarcodes.forEach { claim("lenta:${it.productId}", it.code, it.updatedAt, it.deleted) }
    snapshot.customProductBarcodes.forEach { claim("custom:${it.productId}", it.code, it.updatedAt, it.deleted) }
    fun primary(key: String, code: String, at: Long) {
        if (code.isNotBlank() && key to code !in claims) claim(key, code, at, false)
    }
    snapshot.products.forEach { primary("lenta:${it.id}", it.ean, it.updatedAt) }
    snapshot.customProducts.forEach { primary("custom:${it.id}", it.barcode, it.updatedAt) }
    return buildJsonObject {
        put("products", buildJsonArray {
            snapshot.products.forEach { p -> add(buildJsonObject {
                put("product_key", "lenta:${p.id}"); put("name", p.name)
                put("weighted", p.isWeighted?.let(::JsonPrimitive) ?: JsonNull)
                put("image", p.image); put("pack", p.pack)
                put("estimated_price_kopecks", JsonNull); put("updated_at_ms", p.updatedAt); put("deleted", false)
            }) }
            snapshot.customProducts.forEach { p -> add(buildJsonObject {
                put("product_key", "custom:${p.id}"); put("name", p.name); put("weighted", p.isWeighted)
                put("image", ""); put("pack", "")
                put("estimated_price_kopecks", p.estimatedPriceKopecks?.let(::JsonPrimitive) ?: JsonNull)
                put("updated_at_ms", p.updatedAt); put("deleted", p.deleted)
            }) }
        })
        put("stores", buildJsonArray {
            snapshot.stores.forEach { s -> add(buildJsonObject {
                put("store_id", s.id); put("name", s.name); put("name_key", s.nameKey)
                put("updated_at_ms", s.updatedAt); put("deleted", s.deleted)
            }) }
        })
        put("claims", buildJsonArray {
            claims.values.forEach { row -> add(buildJsonObject {
                put("product_key", row.key); put("code", row.code)
                put("updated_at_ms", row.at); put("deleted", row.deleted)
            }) }
        })
        put("links", buildJsonArray {
            snapshot.storeProducts.forEach { row -> add(buildJsonObject {
                put("store_id", row.storeId); put("product_key", row.productKey)
                put("price_kopecks", row.priceKopecks?.let(::JsonPrimitive) ?: JsonNull)
                put("updated_at_ms", row.updatedAt); put("deleted", row.deleted)
            }) }
        })
    }
}
