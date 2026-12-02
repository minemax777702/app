package com.mok.buylist.cloud

import com.mok.buylist.sync.SharedCatalog
import com.mok.buylist.sync.Snapshot
import com.mok.buylist.sync.SyncCodec
import kotlinx.serialization.json.*
import java.security.MessageDigest
import java.util.Base64

internal fun catalogPayloadDigest(payload: String): String =
    MessageDigest.getInstance("MD5").digest(payload.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }

internal fun encodeCatalogWire(snapshot: Snapshot): String =
    Base64.getEncoder().encodeToString(SyncCodec.encode(SharedCatalog.only(snapshot)))

internal fun decodeCatalogWire(payload: String): Snapshot {
    require(payload.length <= 8_388_608) { "Catalog payload exceeds limit" }
    if (payload.isBlank()) return Snapshot()
    return SharedCatalog.only(SyncCodec.decode(Base64.getDecoder().decode(payload)))
}

internal data class CatalogRemote(
    val revision: Long,
    val payload: String,
    val requiresCanonicalRewrite: Boolean = false,
    val rowsText: String? = null,
) {
    val isRowsV2: Boolean get() = rowsText != null
    val digest: String get() = catalogPayloadDigest(rowsText ?: payload)
    fun snapshot(): Snapshot = rowsText?.let { decodeRelationalCatalog(Json.parseToJsonElement(it).jsonObject) }
        ?: decodeCatalogWire(payload)
}

/** Сохраняет прежний формат кеша и проверяет целостность перед использованием. */
internal fun encodeCatalogBaseline(baseline: CatalogRemote): String = buildJsonObject {
    put("revision", baseline.revision)
    put("digest", baseline.digest)
    if (baseline.isRowsV2) put("rows_text", requireNotNull(baseline.rowsText))
    else put("payload", baseline.payload)
}.toString()

internal fun decodeCatalogBaseline(text: String): CatalogRemote {
    val row = Json.parseToJsonElement(text).jsonObject
    val revision = row.getValue("revision").jsonPrimitive.long
    val rowsText = row["rows_text"]?.jsonPrimitive?.contentOrNull
    val payload = row["payload"]?.jsonPrimitive?.contentOrNull
    require(revision >= 0 && (rowsText != null) != (payload != null))
    val baseline = CatalogRemote(revision, payload.orEmpty(), rowsText = rowsText)
    require(baseline.payload.length <= 8_388_608 &&
        (rowsText?.toByteArray(Charsets.UTF_8)?.size ?: 0) <= 16_777_216 &&
        baseline.digest == row.getValue("digest").jsonPrimitive.content)
    baseline.snapshot()
    return baseline
}


// Порядок ключей jsonb PostgreSQL: длина ключа, затем байтовое сравнение.
// Сохраняем исходные строки объектов, не сериализуем их повторно в Kotlin.
private val catalogRowSections = listOf("links", "tombs", "claims", "stores", "products")
private val catalogRowHash = Regex("^[0-9a-f]{32}$")

private fun splitCatalogRows(text: String): Map<String, List<String>> {
    var pos = 0
    fun consume(value: String) {
        require(text.startsWith(value, pos)) { "Noncanonical catalog row text" }
        pos += value.length
    }
    consume("{")
    val result = linkedMapOf<String, List<String>>()
    for ((index, section) in catalogRowSections.withIndex()) {
        if (index != 0) consume(", ")
        consume("\"$section\": [")
        val rows = mutableListOf<String>()
        while (pos < text.length && text[pos] != ']') {
            if (rows.isNotEmpty()) consume(", ")
            val start = pos
            require(text.getOrNull(pos) == '{')
            var depth = 0
            var quoted = false
            var escaped = false
            do {
                require(pos < text.length)
                val c = text[pos++]
                if (quoted) {
                    when {
                        escaped -> escaped = false
                        c == '\\' -> escaped = true
                        c == '"' -> quoted = false
                    }
                } else {
                    when (c) {
                        '"' -> quoted = true
                        '{', '[' -> depth++
                        '}', ']' -> depth--
                    }
                }
            } while (depth > 0 || quoted)
            require(depth == 0)
            rows.add(text.substring(start, pos))
        }
        consume("]")
        result[section] = rows
    }
    consume("}")
    require(pos == text.length)
    return result
}

private fun renderCatalogRows(sections: Map<String, List<String>>): String =
    catalogRowSections.joinToString(", ", "{", "}") { section ->
        "\"$section\": " + sections.getValue(section).joinToString(", ", "[", "]")
    }

/** Неподдерживаемый или слишком большой кеш безопасно читается целиком. */
internal fun catalogRowsManifest(cached: CatalogRemote): JsonObject? {
    val text = cached.rowsText ?: return null
    return runCatching {
        val sections = splitCatalogRows(text)
        buildJsonObject {
            for ((section, rows) in sections) {
                put(section, JsonArray(rows.map { JsonPrimitive(catalogPayloadDigest(it)) }))
            }
        }.takeIf { it.toString().toByteArray(Charsets.UTF_8).size <= 1_000_000 }
    }.getOrNull()
}

private fun applyCatalogRowsDelta(cached: CatalogRemote, response: JsonObject): String {
    require(cached.isRowsV2)
    require(response.getValue("base_revision").jsonPrimitive.long == cached.revision)
    require(response.getValue("base_digest").jsonPrimitive.content == cached.digest)
    require(response.getValue("revision").jsonPrimitive.long > cached.revision)
    val sections = splitCatalogRows(requireNotNull(cached.rowsText)).toMutableMap()
    val patches = response.getValue("sections").jsonObject
    require(patches.keys.all { it in catalogRowSections })
    for ((section, rawPatch) in patches) {
        val patch = rawPatch.jsonObject
        val order = patch.getValue("order").jsonArray.map { it.jsonPrimitive.content }
        require(order.all(catalogRowHash::matches) && order.size == order.toSet().size)
        val known = sections.getValue(section).associateBy(::catalogPayloadDigest).toMutableMap()
        val updates = patch.getValue("rows").jsonObject
        require(updates.keys.all { it in order })
        for ((hash, value) in updates) {
            val row = value.jsonPrimitive.content
            require(catalogPayloadDigest(row) == hash)
            require(Json.parseToJsonElement(row) is JsonObject)
            known[hash] = row
        }
        sections[section] = order.map { known.getValue(it) }
    }
    return renderCatalogRows(sections)
}

/** The row-only protocol verifies the exact UTF-8 server JSON independently of deflate. */
internal fun acceptCatalogRowsV2(cached: CatalogRemote?, response: JsonObject): CatalogRemote {
    val revision = response.getValue("revision").jsonPrimitive.long
    val digest = response.getValue("digest").jsonPrimitive.content
    require(revision >= 0 && digest.matches(Regex("^[0-9a-f]{32}$")))
    val result = when (response.getValue("mode").jsonPrimitive.content) {
        "rows_v2" -> {
            val text = response.getValue("rows_text").jsonPrimitive.content
            require(text.toByteArray(Charsets.UTF_8).size <= 16_777_216)
            CatalogRemote(revision, "", rowsText = text)
        }
        "delta_v2" -> {
            val text = applyCatalogRowsDelta(requireNotNull(cached), response)
            require(text.toByteArray(Charsets.UTF_8).size <= 16_777_216)
            CatalogRemote(revision, "", rowsText = text)
        }
        "unchanged_v2" -> requireNotNull(cached).also { require(it.isRowsV2 && it.revision == revision) }
        else -> error("Unknown row catalog response")
    }
    require(result.digest == digest) { "Row catalog integrity check failed" }
    result.snapshot()
    return result
}

/** A row patch preserves all legacy fields, including primary codes, raw claims
 * and product tombstones, which the relational projection intentionally omits.
 * No purchase or private list data enters this wire format.
 */
internal fun catalogWirePatch(before: Snapshot, after: Snapshot): JsonObject {
    val old = SharedCatalog.only(before)
    val next = SharedCatalog.only(after)
    val removed = linkedMapOf<String, JsonElement>()
    fun <T> changed(section: String, previous: List<T>, current: List<T>, key: (T) -> String): List<T> {
        val a = previous.associateBy(key)
        val b = current.associateBy(key)
        require(a.size == previous.size && b.size == current.size)
        val missing = a.keys - b.keys
        if (missing.isNotEmpty()) removed[section] = JsonArray(missing.sorted().map(::JsonPrimitive))
        return current.filter { a[key(it)] != it }
    }
    val upsert = Snapshot(
        products = changed("products", old.products, next.products) { it.id.toString() },
        productBarcodes = changed("productBarcodes", old.productBarcodes, next.productBarcodes) { rowKey(it.productId.toString(), it.code) },
        customProducts = changed("customProducts", old.customProducts, next.customProducts) { it.id },
        stores = changed("stores", old.stores, next.stores) { it.id },
        customProductBarcodes = changed("customProductBarcodes", old.customProductBarcodes, next.customProductBarcodes) { rowKey(it.productId, it.code) },
        storeProducts = changed("storeProducts", old.storeProducts, next.storeProducts) { rowKey(it.storeId, it.productKey) },
        tombs = changed("tombs", old.tombs, next.tombs) { rowKey(it.kind.code.toString(), it.key) },
    )
    return buildJsonObject {
        put("upsert", encodeCatalogWire(upsert))
        put("remove", JsonObject(removed))
    }
}
private fun rowKey(vararg parts: String) = JsonArray(parts.map(::JsonPrimitive)).toString()

internal fun applyCatalogWirePatch(before: Snapshot, patch: JsonObject): Snapshot {
    val base = SharedCatalog.only(before)
    val upsert = decodeCatalogWire(patch.getValue("upsert").jsonPrimitive.content)
    val removed = patch.getValue("remove").jsonObject
    require(removed.keys.all { it in setOf("products", "productBarcodes", "customProducts", "stores", "customProductBarcodes", "storeProducts", "tombs") })
    fun <T> apply(section: String, previous: List<T>, changes: List<T>, key: (T) -> String, order: Comparator<T>): List<T> {
        val rows = previous.associateBy(key).toMutableMap()
        removed[section]?.jsonArray?.forEach { rows.remove(it.jsonPrimitive.content) }
        changes.forEach { rows[key(it)] = it }
        return rows.values.sortedWith(order)
    }
    return Snapshot(
        products = apply("products", base.products, upsert.products, { it.id.toString() }, compareBy { it.id.toString() }),
        productBarcodes = apply("productBarcodes", base.productBarcodes, upsert.productBarcodes, { rowKey(it.productId.toString(), it.code) }, compareBy<com.mok.buylist.data.StoredProductBarcode> { it.productId }.thenBy { it.code }),
        customProducts = apply("customProducts", base.customProducts, upsert.customProducts, { it.id }, compareBy { it.id }),
        stores = apply("stores", base.stores, upsert.stores, { it.id }, compareBy { it.id }),
        customProductBarcodes = apply("customProductBarcodes", base.customProductBarcodes, upsert.customProductBarcodes, { rowKey(it.productId, it.code) }, compareBy<com.mok.buylist.data.CustomProductBarcode> { it.productId }.thenBy { it.code }),
        storeProducts = apply("storeProducts", base.storeProducts, upsert.storeProducts, { rowKey(it.storeId, it.productKey) }, compareBy<com.mok.buylist.data.StoreProduct> { it.storeId }.thenBy { it.productKey }),
        tombs = apply("tombs", base.tombs, upsert.tombs, { rowKey(it.kind.code.toString(), it.key) }, compareBy<com.mok.buylist.sync.SyncTomb> { it.kind.code }.thenBy { it.key }),
    )
}

/** Verify every revision and the reconstructed encoded payload, falling back
 * to a full fetch if a legacy client skipped a revision or a codec differs.
 */
internal fun acceptCatalogFeed(cached: CatalogRemote?, response: JsonObject): CatalogRemote {
    val revision = response.getValue("revision").jsonPrimitive.long
    val digest = response.getValue("digest").jsonPrimitive.content
    require(revision >= 0 && digest.matches(Regex("^[0-9a-f]{32}$")))
    val result = when (response.getValue("mode").jsonPrimitive.content) {
        "full" -> CatalogRemote(revision, response.getValue("payload").jsonPrimitive.content)
        "rows" -> {
            val rows = response.getValue("rows").jsonObject
            val remote = CatalogRemote(revision, encodeCatalogWire(decodeRelationalCatalog(rows)))
            val repairText = response["repair_rows_text"]?.jsonPrimitive?.contentOrNull
            if (repairText != null) {
                val repairDigest = response.getValue("repair_rows_digest").jsonPrimitive.content
                require(catalogPayloadDigest(repairText) == repairDigest &&
                    Json.parseToJsonElement(repairText) == rows) { "Relational repair integrity check failed" }
                if (remote.digest != digest) remote.copy(requiresCanonicalRewrite = true) else remote
            } else remote
        }
        "unchanged" -> requireNotNull(cached).also { require(it.revision == revision) }
        "delta" -> {
            var current = requireNotNull(cached)
            val patches = response.getValue("patches").jsonArray
            require(patches.size in 1..64)
            for (entry in patches) {
                val row = entry.jsonObject
                val next = row.getValue("revision").jsonPrimitive.long
                require(next == current.revision + 1 && row.getValue("base_digest").jsonPrimitive.content == current.digest)
                val decoded = applyCatalogWirePatch(decodeCatalogWire(current.payload), row.getValue("patch").jsonObject)
                current = CatalogRemote(next, encodeCatalogWire(decoded))
                require(current.digest == row.getValue("digest").jsonPrimitive.content)
            }
            require(current.revision == revision)
            current
        }
        else -> error("Unknown catalog feed mode")
    }
    require(result.payload.length <= 8_388_608 && (result.digest == digest ||
        (response.getValue("mode").jsonPrimitive.content == "rows" && result.requiresCanonicalRewrite))) {
        "Catalog feed integrity check failed"
    }
    return result
}
