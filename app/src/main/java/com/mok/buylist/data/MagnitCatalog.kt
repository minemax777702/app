package com.mok.buylist.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** Public storefront tested for the branch selected by the user. No credentials. */
internal const val MAGNIT_STORE_CODE = "992105"
internal const val MAGNIT_STORE_TYPE = "2"
internal const val MAGNIT_STORE_NAME = "Магнит"
internal const val MAGNIT_PAGE_SIZE = 20

internal data class MagnitProduct(
    val externalId: String,
    val name: String,
    val priceKopecks: Long?,
    val oldPriceKopecks: Long?,
    val isWeighted: Boolean,
    val image: String,
    val stock: Int?,
) {
    val catalogId: String get() = magnitCatalogId(externalId)
}

/**
 * RFC 9562 custom UUID v8: reserved provider namespace + reversible 48-bit numeric
 * product ID. Existing V2 catalog/backup/redirect contracts can carry the identity
 * without conflating it with a Lenta ID, EAN or name. Never use a title as identity.
 */
private const val MAGNIT_ID_PREFIX = "6d61676e-6974-8000-8000-"
internal fun magnitCatalogId(externalId: String): String {
    val id = externalId.toLongOrNull()?.takeIf { it in 1..0xffffffffffffL }
        ?: error("Некорректный ID товара Магнита")
    return MAGNIT_ID_PREFIX + id.toString(16).padStart(12, '0')
}
internal fun magnitExternalId(catalogId: String): String? =
    catalogId.takeIf { it.startsWith(MAGNIT_ID_PREFIX) && it.length == 36 }
        ?.removePrefix(MAGNIT_ID_PREFIX)?.toLongOrNull(16)?.takeIf { it > 0 }?.toString()

/** Only a known provider identity authorizes an automatic price update. */
internal fun magnitArticleForProduct(key: String, redirects: Map<String, String> = emptyMap()): String? {
    val target = redirects[key] ?: key
    val candidates = (listOf(target) + redirects.filterValues { it == target }.keys)
        .filter { it.startsWith("custom:") }
        .mapNotNull { magnitExternalId(it.removePrefix("custom:")) }.distinct()
    return candidates.singleOrNull()
}

/** Search by article first, then by the full name; never substitute a similar SKU. */
internal suspend fun findMagnitRefreshProduct(
    externalId: String,
    name: String,
    search: suspend (String, Int) -> MagnitSearchPage,
): MagnitProduct? {
    val queries = listOf(externalId, name.trim()).filter { it.length in 2..200 }.distinct()
    for (query in queries) {
        var offset = 0
        for (pageIndex in 0 until (if (query == externalId) 1 else 5)) {
            val page = search(query, offset)
            page.products.firstOrNull { it.externalId == externalId }?.let { return it }
            if (!page.hasMore) break
            offset += MAGNIT_PAGE_SIZE
        }
    }
    return null
}

internal fun isMagnitImage(value: String): Boolean = runCatching {
    val uri = URI(value)
    uri.scheme == "https" && uri.host == "images-foodtech.magnit.ru" && uri.userInfo == null &&
        (uri.port == -1 || uri.port == 443)
}.getOrDefault(false)

internal data class MagnitSearchPage(val products: List<MagnitProduct>, val hasMore: Boolean)

internal fun parseMagnitSearch(raw: String): MagnitSearchPage {
    val root = Json.parseToJsonElement(raw) as? JsonObject ?: error("Некорректный ответ Магнита")
    val items = root["items"] as? JsonArray ?: error("В ответе Магнита нет товаров")
    fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
    fun JsonObject.money(key: String) = (get(key) as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 }
    val products = items.mapNotNull { element ->
        val item = element as? JsonObject ?: return@mapNotNull null
        val id = (item.string("productId") ?: item.string("id"))?.toLongOrNull()
            ?.takeIf { it in 1..0xffffffffffffL }?.toString() ?: return@mapNotNull null
        val name = item.string("name")?.trim()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val store = item.string("storeCode")
        check(store == null || store == MAGNIT_STORE_CODE) { "Магазин в ответе изменился" }
        val weighted = item["weighted"] as? JsonObject
        val isWeighted = (weighted?.get("isWeighted") as? JsonPrimitive)?.booleanOrNull
            ?: return@mapNotNull null
        // Never treat the price for a weighted sales increment as RUB/kg.
        val price = if (isWeighted) weighted?.money("unitPrice") else item.money("price")
        val oldPrice = if (isWeighted) null else (item["promotion"] as? JsonObject)?.money("oldPrice")
            ?.takeIf { price != null && it > price }
        val image = (item["gallery"] as? JsonArray).orEmpty().firstNotNullOfOrNull { entry ->
            val photo = entry as? JsonObject ?: return@firstNotNullOfOrNull null
            photo.string("url")?.takeIf { photo.string("type") == "IMAGE" && isMagnitImage(it) }
        }.orEmpty()
        MagnitProduct(id, name, price, oldPrice, isWeighted, image,
            (item["quantity"] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 })
    }.distinctBy { it.externalId }
    check(items.isEmpty() || products.isNotEmpty()) { "Структура каталога Магнита изменилась" }
    return MagnitSearchPage(products, items.size >= MAGNIT_PAGE_SIZE)
}

/** A single bounded HTTP client, with short-lived page cache and request coalescing. */
internal class MagnitCatalog {
    private data class Key(val query: String, val offset: Int)
    private data class Cached(val at: Long, val page: MagnitSearchPage)
    private val cache = LinkedHashMap<Key, Cached>(64, 0.75f, true)
    private val mutex = Mutex()

    suspend fun search(query: String, offset: Int): MagnitSearchPage {
        val text = query.trim()
        require(text.length in 2..200 && offset >= 0)
        if (isBarcodeSearch(text)) return MagnitSearchPage(emptyList(), false)
        return cachedPage(text, offset)
    }

    /** Preview lookup is article-verified, but may reuse recent search pages. */
    suspend fun preview(externalId: String, name: String): MagnitProduct? =
        findMagnitRefreshProduct(externalId, name, ::cachedPage)

    private suspend fun cachedPage(text: String, offset: Int): MagnitSearchPage {
        val key = Key(text.lowercase(java.util.Locale.ROOT), offset)
        return mutex.withLock {
            val now = System.nanoTime()
            cache[key]?.takeIf { now - it.at < TimeUnit.MINUTES.toNanos(15) }?.let {
                return@withLock it.page
            }
            val result = fetch(text, offset)
            cache[key] = Cached(System.nanoTime(), result)
            while (cache.size > 64) cache.remove(cache.keys.first())
            result
        }
    }

    /** Explicit refresh bypasses the normal search cache, including numeric barcode filtering. */
    suspend fun refresh(externalId: String, name: String): MagnitProduct? =
        findMagnitRefreshProduct(externalId, name) { query, offset ->
            mutex.withLock {
                val page = fetch(query, offset)
                cache[Key(query.lowercase(java.util.Locale.ROOT), offset)] = Cached(System.nanoTime(), page)
                while (cache.size > 64) cache.remove(cache.keys.first())
                page
            }
        }

    private suspend fun fetch(query: String, offset: Int): MagnitSearchPage = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("term", query)
            putJsonObject("pagination") { put("limit", MAGNIT_PAGE_SIZE); put("offset", offset) }
            putJsonObject("sort") { put("order", "desc"); put("type", "popularity") }
            put("includeAdultGoods", false)
            put("storeCode", MAGNIT_STORE_CODE)
            put("storeType", MAGNIT_STORE_TYPE)
            put("catalogType", "1")
        }.toString().toByteArray(Charsets.UTF_8)
        val connection = URL("https://magnit.ru/webgate/v2/goods/search").openConnection() as HttpURLConnection
        val started = System.nanoTime()
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 8_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Accept-Language", "ru-RU,ru;q=0.9")
            connection.setRequestProperty("Origin", "https://magnit.ru")
            connection.setRequestProperty("Referer", "https://magnit.ru/")
            connection.setRequestProperty("User-Agent", "BuyList/1.2")
            connection.setFixedLengthStreamingMode(payload.size)
            connection.outputStream.use { it.write(payload) }
            check(connection.responseCode == 200) { "Магнит: HTTP " + connection.responseCode }
            val output = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    coroutineContext.ensureActive()
                    check(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(25)) { "Магнит: время ожидания истекло" }
                    val n = input.read(buffer)
                    if (n < 0) break
                    check(output.size() + n <= 2_000_000) { "Слишком большой ответ Магнита" }
                    output.write(buffer, 0, n)
                }
            }
            coroutineContext.ensureActive()
            parseMagnitSearch(output.toString(Charsets.UTF_8.name()))
        } finally {
            connection.disconnect()
        }
    }
}
