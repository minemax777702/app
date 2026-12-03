package com.mok.buylist.cloud

import com.mok.buylist.sync.Snapshot
import kotlinx.serialization.json.*
import java.security.MessageDigest

internal fun catalogPayloadDigest(payload: String): String =
    MessageDigest.getInstance("MD5").digest(payload.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }

/** Verified V2 rows; a baseline is immutable and derived values are computed once. */
internal data class CatalogRemote(val revision: Long, val rowsText: String) {
    val digest: String by lazy { catalogPayloadDigest(rowsText) }
    private val decoded: Snapshot by lazy { decodeRelationalCatalog(Json.parseToJsonElement(rowsText).jsonObject) }
    val manifest: JsonObject? by lazy { catalogRowsManifest(this) }
    val cardProtection: com.mok.buylist.sync.CatalogCardProtection by lazy {
        val fields = Json.parseToJsonElement(rowsText).jsonObject.getValue("products").jsonArray.mapNotNull { element ->
            val row = element.jsonObject
            val locked = row["admin_card_fields"]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet().orEmpty()
            if (locked.isEmpty() || row["deleted"]?.jsonPrimitive?.booleanOrNull == true) null
            else row.getValue("product_key").jsonPrimitive.content to locked
        }.toMap()
        com.mok.buylist.sync.CatalogCardProtection(snapshot(), fields)
    }
    fun snapshot(): Snapshot = decoded
}

internal fun encodeCatalogBaseline(baseline: CatalogRemote): String = buildJsonObject {
    put("revision", baseline.revision)
    put("digest", baseline.digest)
    put("rows_text", baseline.rowsText)
}.toString()

/** An old binary cache is disposable; Room is the offline source of truth. */
internal fun decodeCatalogBaseline(text: String): CatalogRemote {
    val row = Json.parseToJsonElement(text).jsonObject
    val revision = row.getValue("revision").jsonPrimitive.long
    val rowsText = row.getValue("rows_text").jsonPrimitive.content
    require(revision >= 0 && "payload" !in row && rowsText.toByteArray(Charsets.UTF_8).size <= 16_777_216)
    val baseline = CatalogRemote(revision, rowsText)
    require(baseline.digest == row.getValue("digest").jsonPrimitive.content)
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
    val text = cached.rowsText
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
    require(response.getValue("base_revision").jsonPrimitive.long == cached.revision)
    require(response.getValue("base_digest").jsonPrimitive.content == cached.digest)
    require(response.getValue("revision").jsonPrimitive.long > cached.revision)
    val sections = splitCatalogRows(cached.rowsText).toMutableMap()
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
            CatalogRemote(revision, text)
        }
        "delta_v2" -> {
            val text = applyCatalogRowsDelta(requireNotNull(cached), response)
            require(text.toByteArray(Charsets.UTF_8).size <= 16_777_216)
            CatalogRemote(revision, text)
        }
        "unchanged_v2" -> requireNotNull(cached).also { require(it.revision == revision) }
        else -> error("Unknown row catalog response")
    }
    require(result.digest == digest) { "Row catalog integrity check failed" }
    result.snapshot()
    return result
}
