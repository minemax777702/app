package com.mok.buylist.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.net.URL
import kotlin.coroutines.coroutineContext

/** Public catalog candidates from issue #18. Test codes are not verified shop locations. */
internal enum class X5DiagnosticSource(val label: String, val base: String,
    val exampleCode: String, val defaultMode: String, val site: String) {
    CHIZHIK("Чижик", "https://app.chizhik.club/delivery/api", "HBTC", "store", "https://chizhik.club/"),
    PYATEROCHKA("Пятёрочка", "https://5d.5ka.ru/api", "J059", "delivery", "https://5ka.ru/"),
    PEREKRESTOK("Перекрёсток", "https://x5m.x5.ru/tcx/api", "XSEO", "store", "https://www.perekrestok.ru/");
}

internal data class X5DiagnosticRequest(val source: X5DiagnosticSource,
    val code: String, val mode: String, val query: String, val limit: Int = 12, val offset: Int? = null) {
    fun url(): String {
        require(code.matches(Regex("[A-Za-z0-9]{2,12}"))) { "Укажите код магазина" }
        require(mode in listOf("store", "delivery"))
        require(query.trim().length in 2..200)
        require(limit in 1..50 && (offset == null || offset in 0..10000))
        val parameters = linkedMapOf("mode" to mode, "include_restrict" to "true",
            "q" to query.trim(), "limit" to limit.toString())
        if (offset != null) parameters["offset"] = offset.toString()
        if (source == X5DiagnosticSource.PEREKRESTOK) parameters["available_status"] = "all"
        val queryString = parameters.entries.joinToString("&") { (key, value) ->
            key + "=" + URLEncoder.encode(value, "UTF-8")
        }
        return source.base + "/catalog/v3/stores/" + code + "/search?" + queryString
    }
}

internal const val X5_MAX_RESPONSE = 2_000_000

/** Export shape and a bounded sample of public catalog attributes only.
 * Never export headers, cookies, HTML, credentials, or arbitrary unknown fields' values.
 * Do not interpret prices or assume availability in diagnostic mode. */
internal fun x5DiagnosticSummary(raw: String): JsonObject {
    val parsed = try {
        // Catalog responses must be JSON containers; the parser may accept bare HTML as a string.
        val first = raw.firstOrNull { !it.isWhitespace() }
        require(first == '{' || first == '[')
        Json.parseToJsonElement(raw)
    } catch (_: Exception) {
        return buildJsonObject { put("kind", "not_json"); put("characters", raw.length) }
    }
    val shape = linkedSetOf<String>()
    fun inspect(node: JsonElement, path: String, depth: Int) {
        if (depth > 8 || shape.size >= 300) return
        when (node) {
            is JsonObject -> node.entries.take(80).forEach { (key, value) ->
                // Keep only identifier-like schema keys, never dynamic values.
                if (key.matches(Regex("[A-Za-z_][A-Za-z0-9_-]{0,60}"))) {
                    val child = if (path.isEmpty()) key else "$path.$key"
                    shape.add(child + ": " + when(value) {
                        is JsonObject -> "object"
                        is JsonArray -> "array"
                        JsonNull -> "null"
                        is JsonPrimitive -> if (value.isString) "string" else "primitive"
                    })
                    inspect(value, child, depth + 1)
                }
            }
            is JsonArray -> node.take(3).forEach { inspect(it, "$path[]", depth + 1) }
            else -> Unit
        }
    }
    inspect(parsed, "", 0)
    val productKeys = setOf("plu", "id", "name", "title", "price", "prices", "regular", "discount",
        "old_price", "oldPrice", "markdown", "cpd_promo_price", "unit", "uom", "measure", "size",
        "weight", "is_weighted", "isWeighted", "quantity", "property_clarification", "is_available",
        "stock_limit", "available", "barcode", "barcodes", "ean", "gtin", "image_links", "image_link",
        "image", "image_url", "normal", "small", "media", "promo", "rebate", "units_to_activate",
        "store_code", "storeCode", "sap_code", "sapCode", "price_type", "value", "amount")
    fun publicSample(node: JsonElement, depth: Int = 0): JsonElement {
        if (depth > 5) return JsonNull
        return when (node) {
            is JsonObject -> JsonObject(node.filterKeys { it in productKeys }.mapValues { (_, v) ->
                publicSample(v, depth + 1)
            })
            is JsonArray -> JsonArray(node.take(4).map { publicSample(it, depth + 1) })
            is JsonPrimitive -> if (node.isString) {
                val value = node.content.take(300)
                // Remove URL query and fragment (may contain signed access parameters).
                JsonPrimitive(if (value.startsWith("http://") || value.startsWith("https://"))
                    value.substringBefore('?').substringBefore('#') else value)
            } else node
        }
    }
    fun locate(node: JsonElement, depth: Int = 0): JsonArray? {
        if (depth > 4) return null
        if (node is JsonArray) {
            if (node.any { it is JsonObject && ("plu" in it || "id" in it) &&
                    ("name" in it || "title" in it) }) return node
            return null
        }
        if (node is JsonObject) {
            for (key in listOf("products", "items", "results", "data")) {
                val child = node[key] ?: continue
                if (child is JsonArray && child.isEmpty()) return child
                locate(child, depth + 1)?.let { return it }
            }
        }
        return null
    }
    val products = locate(parsed)
    return buildJsonObject {
        put("kind", if (products != null) "catalog_candidate" else "json_schema_unknown")
        put("schema", JsonArray(shape.map { JsonPrimitive(it) }))
        if (products != null) {
            put("count", products.size)
            put("products_sample", JsonArray(products.take(12).map { publicSample(it) }))
        }
    }
}

internal data class X5DiagnosticResult(val transport: String, val url: String,
    val status: Int?, val elapsedMs: Long, val outcome: String,
    val contentType: String? = null, val summary: JsonObject? = null) {
    fun report(): String = buildJsonObject {
        put("transport", transport); put("method", "GET"); put("url", url)
        put("http_status", status?.let(::JsonPrimitive) ?: JsonNull)
        put("elapsed_ms", elapsedMs); put("outcome", outcome)
        contentType?.let { put("content_type", it.substringBefore(';').take(100)) }
        summary?.let { put("response", it) }
    }.let { Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), it) }
}

/** One direct anonymous GET. Do not retry denial or follow redirects. */
internal suspend fun runX5HttpDiagnostic(request: X5DiagnosticRequest): X5DiagnosticResult =
    withContext(Dispatchers.IO) {
        val url = request.url()
        val started = System.nanoTime()
        fun elapsed() = (System.nanoTime() - started) / 1_000_000
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 8_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "BuyList-catalog-diagnostic/1.0")
            val status = connection.responseCode
            if (status !in 200..299) return@withContext X5DiagnosticResult("HTTP", url, status,
                elapsed(), "http_error", connection.contentType)
            val bytes = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    coroutineContext.ensureActive()
                    check(elapsed() < 25_000) { "timeout" }
                    val n = input.read(buffer)
                    if (n < 0) break
                    check(bytes.size() + n <= X5_MAX_RESPONSE) { "response_too_large" }
                    bytes.write(buffer, 0, n)
                }
            }
            val summary = x5DiagnosticSummary(bytes.toString(Charsets.UTF_8.name()))
            X5DiagnosticResult("HTTP", url, status, elapsed(), "response_received", connection.contentType, summary)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            X5DiagnosticResult("HTTP", url, null, elapsed(), "network_error:" + e.javaClass.simpleName)
        } finally { connection.disconnect() }
    }
