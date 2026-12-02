package com.mok.buylist.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import kotlin.coroutines.coroutineContext

internal const val PEREKRESTOK_STORE_NAME = "Перекрёсток"
internal const val PEREKRESTOK_STORE_CODE = "XSEO"
private const val X5_ID_PREFIX = "78357065-7265-8000-8000-"

internal fun perekrestokCatalogId(plu: String): String {
    val id = plu.toLongOrNull()?.takeIf { it in 1..0xffffffffffffL }
        ?: error("Некорректный PLU")
    return X5_ID_PREFIX + id.toString(16).padStart(12, '0')
}
internal fun isPerekrestokId(id: String): Boolean =
    id.startsWith(X5_ID_PREFIX) && id.length == 36

internal fun isPerekrestokImage(value: String): Boolean = runCatching {
    val uri = URI(value)
    uri.scheme == "https" && uri.host == "catalog-images.x5static.net" &&
        uri.userInfo == null && (uri.port == -1 || uri.port == 443)
}.getOrDefault(false)

internal fun parsePerekrestokSearch(raw: String): MagnitSearchPage {
    val root = Json.parseToJsonElement(raw) as? JsonObject ?: error("Некорректный ответ X5")
    val items = root["products"] as? JsonArray ?: error("В ответе X5 нет каталога")
    fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
    fun JsonObject.money(key: String): Long? = string(key)?.toBigDecimalOrNull()
        ?.takeIf { it.signum() >= 0 }?.let {
            runCatching { it.movePointRight(2).longValueExact() }.getOrNull()
        }
    val products = items.mapNotNull { element ->
        val item = element as? JsonObject ?: return@mapNotNull null
        val plu = item.string("plu")?.toLongOrNull()?.takeIf { it in 1..0xffffffffffffL }
            ?.toString() ?: return@mapNotNull null
        val name = item.string("name")?.trim()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val weighted = when (item.string("uom")) {
            "кг" -> true
            "шт" -> false
            else -> return@mapNotNull null
        }
        if (weighted && item.string("price_unit_label") != "кг") return@mapNotNull null
        val prices = item["prices"] as? JsonObject
        val regular = prices?.money("regular")
        val discount = prices?.money("discount")?.takeIf { regular != null && it < regular }
        val images = item["image_links"] as? JsonObject
        val image = sequenceOf("small", "normal").flatMap { (images?.get(it) as? JsonArray).orEmpty().asSequence() }
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.firstOrNull(::isPerekrestokImage).orEmpty()
        MagnitProduct(plu, name, discount ?: regular, regular?.takeIf { discount != null }, weighted,
            image, null, PEREKRESTOK_STORE_NAME, item.string("package_quantity").orEmpty().replace('\u00a0', ' '))
    }.distinctBy { it.catalogId }
    check(items.isEmpty() || products.isNotEmpty()) { "Структура каталога X5 изменилась" }
    // Offset support has not been established. Never repeat the first page automatically.
    return MagnitSearchPage(products, false)
}

internal class PerekrestokCatalog {
    suspend fun search(query: String, offset: Int): MagnitSearchPage = withContext(Dispatchers.IO) {
        if (offset != 0 || isBarcodeSearch(query)) return@withContext MagnitSearchPage(emptyList(), false)
        val url = X5DiagnosticRequest(X5DiagnosticSource.PEREKRESTOK, PEREKRESTOK_STORE_CODE,
            "store", query.trim(), limit = 50).url()
        val connection = URL(url).openConnection() as HttpURLConnection
        val started = System.nanoTime()
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 8000
            connection.readTimeout = 10000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "BuyList/1.2")
            val status = connection.responseCode
            check(status == 200) { "Перекрёсток: HTTP $status" }
            val output = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    coroutineContext.ensureActive()
                    check(System.nanoTime() - started < 25_000_000_000L)
                    val n = input.read(buffer)
                    if (n < 0) break
                    check(output.size() + n <= X5_MAX_RESPONSE)
                    output.write(buffer, 0, n)
                }
            }
            parsePerekrestokSearch(output.toString(Charsets.UTF_8.name()))
        } finally { connection.disconnect() }
    }
}
