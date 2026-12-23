package com.mok.buylist.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import com.mok.buylist.sync.TombKind
import androidx.room.withTransaction
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class LentaStore(
    val code: String,
    val city: String,
    val address: String,
    val type: String,
) {
    val fullAddress: String get() = listOf(city, address).filter { it.isNotBlank() }.joinToString(", ")
    val typeLabel: String get() = when (type.lowercase()) {
        "hypermarket", "hyper" -> "Гипермаркет"
        "supermarket", "super" -> "Супермаркет"
        "econom" -> "Лента Эконом"
        "zoo" -> "Зоомагазин"
        "alco" -> "Алкомаркет"
        else -> "Лента"
    }
}

internal data class LentaStorePage(val stores: List<LentaStore>, val hasMore: Boolean)

internal fun resolveLentaStoreId(store: LentaStore, hubs: org.json.JSONArray): Long {
    fun addressTokens(value: String): Set<String> = value.lowercase(java.util.Locale.ROOT)
        .replace('ё', 'е').split(Regex("[^\\p{L}\\p{N}]+"))
        .filter { it.isNotBlank() && it !in setOf("ул", "улица", "д", "дом", "г", "город") }.toSet()
    val address = addressTokens(store.fullAddress)
    val formats = when (store.type.lowercase()) {
        "hypermarket", "hyper" -> setOf("hyper")
        "supermarket", "super" -> setOf("super")
        "econom", "zoo", "alco", "mm" -> setOf(store.type.lowercase())
        else -> emptySet()
    }
    val matching = (0 until hubs.length()).mapNotNull { hubs.optJSONObject(it) }.filter { hub ->
        address.isNotEmpty() && addressTokens(hub.optString("address")).containsAll(address) &&
            (formats.isEmpty() || hub.optString("format").lowercase() in formats) &&
            hub.has("distance") && hub.optDouble("distance", -1.0) == 0.0
    }
    val named = matching.filter { hub ->
        hub.optString("name").filter(Char::isDigit).trimStart('0') == store.code.trimStart('0')
    }
    val candidates = if (named.isNotEmpty()) named else matching
    val ids = candidates.mapNotNull { hub ->
        hub.optLong("storeId").takeIf { it > 0L } ?: hub.optLong("aliasId").takeIf { it > 0L }
    }.distinct()
    return ids.singleOrNull() ?: error("Лента не подтвердила ID выбранного магазина")
}

data class LentaProduct(
    val id: Long, val name: String, val image: String, val pack: String,
    val price: String, val priceType: String, val ean: String, val address: String,
    val stock: Int? = null, val storeId: Long = 0, val channel: String = "lo",
    val fetchedAt: Long = 0,
    val isWeighted: Boolean? = null,
) {
    fun json() = JSONObject().put("id", id).put("name", name).put("image", image)
        .put("package", pack).put("price", price).put("priceType", priceType)
        .put("ean", ean).put("address", address).put("channel", channel)
        .put("storeId", storeId).put("savedAt", fetchedAt)
        .put("isWeight", isWeighted ?: JSONObject.NULL).put("pricePerKg", if (isWeighted == true) price else JSONObject.NULL)

    companion object {
        fun parse(o: JSONObject, address: String, storeId: Long = 0, live: Boolean = false, channel: String = o.optString("channel", "lo")): LentaProduct = LentaProduct(
            id = o.optLong("id"), name = o.optString("name"), image = o.optString("image"),
            pack = o.optString("package"), price = lentaCatalogPrice(o.optString("price"),
                o.optString("pricePerKg"), o.optBoolean("isWeight"), o.optLong("weightGrams")),
            priceType = o.optString("priceType"),
            ean = catalogBarcode(o.optString("ean")).orEmpty(), address = address,
            stock = if (live && o.has("stock") && !o.isNull("stock")) o.optInt("stock") else null,
            storeId = if (storeId != 0L) storeId else o.optLong("storeId"), channel = channel,
            fetchedAt = if (live) System.currentTimeMillis() else o.optLong("savedAt"),
            isWeighted = if (o.has("isWeight") && !o.isNull("isWeight")) o.optBoolean("isWeight") else null,
        )
    }
}

/** One observed catalog per account, independent of the number of open lists. */
internal class LentaCatalogReadModel(db: AppDatabase, scope: CoroutineScope) {
    private val dao = db.shoppingDao()
    private val _ready = MutableStateFlow(false)
    val ready = _ready.asStateFlow()
    val barcodeRows = dao.observeProductBarcodes()
        .stateIn(scope, SharingStarted.Eagerly, emptyList())
    val products = combine(dao.observeLentaProducts(), barcodeRows) { rows, _ ->
        rows.map { it.toProduct() }
    }.onEach { _ready.value = true }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())
}

class LentaCatalog internal constructor(context: Context, private val db: AppDatabase, scope: CoroutineScope,
    private val addressSettings: LentaAddressSettings, private val accountId: String? = null,
    scopeId: String = "", readModel: LentaCatalogReadModel? = null) {
    private val dao = db.shoppingDao(scopeId)
    private val refreshMutex = Mutex()
    val address = addressSettings.addressFor(accountId)
    val storeId = addressSettings.storeIdFor(accountId)
    private val reads = readModel ?: LentaCatalogReadModel(db, scope)
    val ready = reads.ready
    val barcodeRows = reads.barcodeRows
    val products = reads.products

    private data class BarcodeSnapshot(
        val products: List<LentaProduct>,
        val rows: List<StoredProductBarcode>,
        val index: CatalogBarcodeIndex,
    )
    private val barcodeIndexLock = Any()
    private var barcodeSnapshot: BarcodeSnapshot? = null

    /** One active-claim index per catalog emission, rather than a full
     * barcode-table scan for each candidate or each visible image row. */
    fun barcodeAliases(id: Long): Set<String> = synchronized(barcodeIndexLock) {
        val currentProducts = products.value
        val currentRows = barcodeRows.value
        val previous = barcodeSnapshot
        val current = if (previous != null && previous.products === currentProducts && previous.rows === currentRows) previous
        else BarcodeSnapshot(currentProducts, currentRows,
            CatalogBarcodeIndex(emptyList(), currentProducts, emptyList(), currentRows)).also { barcodeSnapshot = it }
        current.index.codes("lenta:$id")
    }

    fun matchesBarcode(product: LentaProduct, scanned: String): Boolean =
        barcodeAliases(product.id).any { com.mok.buylist.sync.barcodeMatches(it, scanned) }

    private suspend fun rememberBarcode(id: Long, code: String?) {
        val barcode = catalogBarcode(code) ?: return
        dao.insertProductBarcode(StoredProductBarcode(id, barcode))
    }

    /** Возвращает текст ошибки или null после успешного сохранения. */
    suspend fun addBarcode(id: Long, raw: String): String? = db.withTransaction {
        val code = raw.trim()
        if (!validProductBarcode(code)) return@withTransaction "Некорректный штрихкод (EAN-8, UPC-A, EAN-13 или GTIN-14)"
        if (dao.findLentaProduct(id) == null) return@withTransaction "Товар удалён"
        val records = dao.getProductBarcodes()
        val activeIds = dao.getLentaProducts().mapTo(HashSet()) { it.id }
        if (records.any { it.productId != id && it.productId in activeIds && !it.deleted &&
                com.mok.buylist.sync.barcodeMatches(it.code, code) }) {
            return@withTransaction "Штрихкод уже привязан к другому товару"
        }
        if (records.any { it.productId == id && !it.deleted && it.code == code }) {
            return@withTransaction "Этот штрихкод уже добавлен"
        }
        val previous = records.firstOrNull { it.productId == id && it.code == code }
        val at = maxOf(com.mok.buylist.sync.MutationClock.next(), (previous?.updatedAt ?: -1L) + 1)
        dao.upsertProductBarcode(StoredProductBarcode(id, code, at, false))
        null
    }

    suspend fun removeBarcode(id: Long, code: String): String? = db.withTransaction {
        val current = dao.getProductBarcodes().firstOrNull {
            it.productId == id && it.code == code && !it.deleted
        } ?: return@withTransaction "Штрихкод не найден"
        dao.upsertProductBarcode(current.copy(updatedAt = maxOf(com.mok.buylist.sync.MutationClock.next(), current.updatedAt + 1), deleted = true))
        null
    }

    suspend fun editBarcode(id: Long, previous: String, replacement: String): String? = db.withTransaction {
        val next = replacement.trim()
        if (!validProductBarcode(next)) return@withTransaction "Некорректный штрихкод (EAN-8, UPC-A, EAN-13 или GTIN-14)"
        val records = dao.getProductBarcodes()
        val current = records.firstOrNull { it.productId == id && it.code == previous && !it.deleted }
            ?: return@withTransaction "Исходный штрихкод не найден"
        if (previous == next) return@withTransaction null
        val activeIds = dao.getLentaProducts().mapTo(HashSet()) { it.id }
        if (records.any { !it.deleted && it.productId in activeIds && (it.productId != id || it.code != previous) &&
                com.mok.buylist.sync.barcodeMatches(it.code, next) }) {
            return@withTransaction "Этот штрихкод уже используется"
        }
        val now = com.mok.buylist.sync.MutationClock.next()
        dao.upsertProductBarcode(current.copy(updatedAt = maxOf(now, current.updatedAt + 1), deleted = true))
        val previouslyUsed = records.firstOrNull { it.productId == id && it.code == next }
        val restoredAt = maxOf(now, (previouslyUsed?.updatedAt ?: -1L) + 1)
        dao.upsertProductBarcode(StoredProductBarcode(id, next, restoredAt, false))
        null
    }

    fun setAddress(value: String) = addressSettings.save(accountId, value)

    suspend fun save(product: LentaProduct, scannedBarcode: String? = null) {
        if (product.id <= 0 || product.name.isBlank()) return
        savePrepared(prepareForSave(product, scannedBarcode), scannedBarcode)
    }

    /** Network enrichment happens before opening a database write transaction. */
    internal suspend fun prepareForSave(product: LentaProduct, scannedBarcode: String? = null): LentaProduct {
        require(product.id > 0 && product.name.isNotBlank())
        // Поисковая выдача не всегда содержит EAN. Запрашиваем карточку только при отсутствии известных кодов.
        val stored = dao.findLentaProduct(product.id)
        val known = catalogBarcode(product.ean) != null || catalogBarcode(scannedBarcode) != null ||
            catalogBarcode(stored?.ean) != null || dao.getProductBarcodes().any { it.productId == product.id && !it.deleted && validProductBarcode(it.code) }
        val enriched = if ((!known || product.isWeighted == null) && product.address.isNotBlank() && product.address == address.value) {
            try {
                val fresh = details(product)
                if (fresh.id == product.id && address.value == product.address)
                    mergeLentaDetails(product, fresh, updatePrice = fresh.isWeighted == true || product.isWeighted == null) else product
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) { product }
        } else product
        return enriched
    }

    /** Only database writes; safe to call inside the receipt import transaction. */
    internal suspend fun savePrepared(enriched: LentaProduct, scannedBarcode: String? = null) {
        require(enriched.id > 0 && enriched.name.isNotBlank())
        val product = enriched
        db.withTransaction {
            val previous = dao.findLentaProduct(product.id)
            val old = previous?.toProduct()
            previous?.let { com.mok.buylist.sync.MutationClock.observe(it.updatedAt) }
            val resolved = if (enriched.isWeighted == null && old?.isWeighted == true) {
                if (old.address == enriched.address && old.storeId == enriched.storeId && old.channel == enriched.channel)
                    mergeLentaDetails(old, enriched, updatePrice = false)
                else enriched.copy(isWeighted = true, price = "")
            } else if (old != null) {
                mergeLentaDetails(old, enriched, updatePrice = true)
            } else enriched
            val saved = resolved.copy(ean = catalogBarcode(resolved.ean) ?: catalogBarcode(old?.ean).orEmpty(), stock = null)
            val deletedAt = dao.getTombstones().firstOrNull { it.kind == TombKind.PRODUCT.code && it.target == product.id.toString() }?.deletedAt ?: 0
            old?.let(::lentaOutletObservation)?.let { dao.insertOutletPrice(it) }
            lentaOutletObservation(saved)?.let { dao.insertOutletPrice(it) }
            dao.upsertLentaProduct(saved.toStored().copy(updatedAt = maxOf(com.mok.buylist.sync.MutationClock.next(), deletedAt + 1)))
            ensureWeightedItems(saved)
            // Если Лента заменила EAN у того же ID, старый код остаётся доступным.
            rememberBarcode(product.id, old?.ean)
            rememberBarcode(product.id, saved.ean)
            rememberBarcode(product.id, scannedBarcode)
        }
    }

    /** Read committed catalog metadata rather than waiting for the asynchronous Room flow. */
    suspend fun savedProduct(id: Long): LentaProduct? = dao.findLentaProduct(id)?.toProduct()

    private suspend fun ensureWeightedItems(product: LentaProduct) {
        if (product.isWeighted != true) return
        dao.getItems().filter { !it.deleted && it.productId == product.id && it.weightGrams == null }.forEach {
            dao.updateItem(it.copy(weightGrams = 1000, quantity = 1,
                updatedAt = maxOf(com.mok.buylist.sync.MutationClock.next(), it.updatedAt + 1)))
        }
    }

    suspend fun removeById(id: Long) {
        db.withTransaction {
            dao.findLentaProduct(id)?.let { com.mok.buylist.sync.MutationClock.observe(it.updatedAt) }
            val at = com.mok.buylist.sync.MutationClock.next()
            dao.deleteLentaProduct(id)
            dao.deleteProductBarcodes(id)
            dao.upsertTombstone(Tombstone(TombKind.PRODUCT.code, id.toString(), at))
            dao.upsertStoreProducts(retiredStoreMemberships(dao.getStoreProducts(), at) { it.productKey == "lenta:$id" })
        }
    }

    internal suspend fun searchStores(query: String, page: Int = 1): LentaStorePage = withContext(Dispatchers.IO) {
        require(page >= 1)
        val data = call("storefront_stores_list", JSONObject().put("query", query.trim()).put("page", page))
        val items = data.getJSONArray("items")
        val stores = (0 until items.length()).mapNotNull { index ->
            val item = items.getJSONObject(index)
            val code = item.optString("id")
            val address = item.optString("address")
            if (code.isBlank() || address.isBlank() || !item.optBoolean("pickupAvailable")) null
            else LentaStore(code, item.optString("city"), address, item.optString("type"))
        }
        LentaStorePage(stores, page.toLong() * 10L < data.optLong("total", page.toLong() * 10L))
    }

    internal suspend fun resolveStore(store: LentaStore): Long = withContext(Dispatchers.IO) {
        val data = call("storefront_resolve_store", JSONObject().put("storeCode", store.code))
        resolveLentaStoreId(store, data.getJSONArray("hubs"))
    }

    suspend fun search(query: String, address: String, page: Int = 1, storeId: Long = 0): List<LentaProduct> = withContext(Dispatchers.IO) {
        require(page >= 1)
        val args = JSONObject().put("query", query).put("page", page).put("channel", "locc")
        val selected = storeId.takeIf { it > 0L } ?: addressSettings.storeIdForAddress(accountId, address)
        require(selected > 0L) { "Укажите ID магазина Ленты в настройках" }
        args.put("storeId", selected)
        val data = call("storefront_products_search", args)
        val items = data.getJSONArray("items")
        val responseStoreId = data.optLong("storeId", selected)
        check(selected == responseStoreId) { "Магазин в ответе изменился" }
        val parsed = (0 until items.length()).map { LentaProduct.parse(items.getJSONObject(it), address, responseStoreId, live = true, channel = "locc") }
        // В выдаче нет признака веса. Уточняем подозрительные позиции параллельно, не перегружая MCP.
        kotlinx.coroutines.coroutineScope {
            val permits = kotlinx.coroutines.sync.Semaphore(4)
            parsed.map { product ->
                async {
                    if (product.isWeighted != null || !likelyLentaWeight(product.name, product.pack)) product
                    else {
                        permits.acquire()
                        try { details(product) }
                        catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: Exception) { product.copy(price = "") }
                        finally { permits.release() }
                    }
                }
            }.map { it.await() }
        }
    }

    suspend fun details(product: LentaProduct): LentaProduct = withContext(Dispatchers.IO) {
        val args = JSONObject().put("id", product.id).put("channel", "locc")
        val selected = product.storeId.takeIf { it > 0L } ?: addressSettings.storeIdForAddress(accountId, product.address)
        require(selected > 0L) { "Укажите ID магазина Ленты в настройках" }
        args.put("storeId", selected)
        val data = call("storefront_product_details", args)
        val resolvedStore = data.optLong("storeId", selected)
        check(selected == resolvedStore) { "Магазин в ответе изменился" }
        val item = data.getJSONObject("item")
        LentaProduct.parse(item, product.address, resolvedStore, live = true, channel = "locc").also {
            check(it.id == product.id) { "Лента вернула другой товар" }
        }
    }

    /** A manually configured store price is synced in store_products, not in API metadata. */
    suspend fun hasManualPrice(id: Long): Boolean {
        val identities = sharedCatalogIdentities(dao.getLentaProducts().map { it.toProduct() },
            dao.getCustomProducts(), dao.getProductBarcodes(), dao.getCustomProductBarcodes())
        val key = "lenta:$id"
        return dao.getPricedStoreProducts(lentaStoreId()).any { (identities[it.productKey] ?: it.productKey) == (identities[key] ?: key) }
    }

    /** Обновляет карточку независимо от доступности цены; ручная цена хранится отдельно. */
    internal suspend fun refreshProduct(id: Long): ProductRefreshResult = refreshMutex.withLock {
        val currentAddress = address.value
        require(currentAddress.isNotBlank()) { "Укажите адрес магазина" }
        val product = dao.findLentaProduct(id)?.toProduct()
            ?: error("Товар не найден в базе")
        val selectedStoreId = addressSettings.storeIdForAddress(accountId, currentAddress)
        require(selectedStoreId > 0L) { "Укажите ID магазина Ленты в настройках" }
        val fresh = details(product.copy(address = currentAddress, storeId = selectedStoreId))
        require(fresh.id == id && fresh.address == currentAddress && fresh.channel == "locc") {
            "Лента вернула данные другого товара"
        }
        db.withTransaction {
            check(address.value == currentAddress && storeId.value == selectedStoreId) { "Магазин изменился" }
            val existing = dao.findLentaProduct(id)?.toProduct()
                ?: error("Товар удалён из базы")
            val manual = hasManualPrice(id)
            val priceAvailable = parsePriceKopecks(fresh.price) != null
            if (!priceAvailable) android.util.Log.w("LentaPrice", "Article $id: no usable price; weighted=${fresh.isWeighted}, stock=${fresh.stock}, outlet=${fresh.storeId}")
            // A manual override controls presentation only; keep observing the actual storefront.
            val saved = mergeLentaDetails(existing, fresh, updatePrice = priceAvailable)
            lentaOutletObservation(existing)?.let { dao.insertOutletPrice(it) }
            lentaOutletObservation(saved)?.let { dao.insertOutletPrice(it) }
            val current = checkNotNull(dao.findLentaProduct(id))
            val next = saved.toStored()
            val metadataChanged = next.name != current.name || next.pack != current.pack || next.image != current.image ||
                next.ean != current.ean || next.isWeighted != current.isWeighted
            val stamp = if (metadataChanged) maxOf(current.updatedAt + 1, com.mok.buylist.sync.MutationClock.next()) else current.updatedAt
            dao.upsertLentaProduct(next.copy(updatedAt = stamp))
            ensureWeightedItems(saved)
            rememberBarcode(id, existing.ean)
            rememberBarcode(id, fresh.ean)
            val hasBarcode = dao.getProductBarcodes().any { it.productId == id && !it.deleted }
            ProductRefreshResult(hasBarcode, manual, priceAvailable)
        }
    }

    private val mcp = LentaMcpClient()

    private fun call(name: String, args: JSONObject): JSONObject = mcp.call(name, args)
}

internal class LentaMcpClient(
    private val endpoint: URL = URL("https://mcp.lenta.com/mcp"),
) {
    private data class Session(val version: String, val id: String?)
    private data class Reply(val payload: JSONObject?, val sessionId: String?)
    private class HttpFailure(val status: Int) : java.io.IOException("HTTP $status")

    private val sessionLock = Any()
    private val requestIds = java.util.concurrent.atomic.AtomicLong()
    private var session: Session? = null

    private fun request(method: String, params: JSONObject, notification: Boolean = false): JSONObject =
        JSONObject().put("jsonrpc", "2.0").put("method", method).put("params", params).apply {
            if (!notification) put("id", requestIds.incrementAndGet())
        }

    private fun activeSession(): Session = synchronized(sessionLock) {
        session ?: run {
            val initialization = request("initialize", JSONObject()
                .put("protocolVersion", "2025-03-26")
                .put("capabilities", JSONObject())
                .put("clientInfo", JSONObject().put("name", "BuyList").put("version", "1.0")))
            val reply = exchange(initialization, null)
            val version = rpcResult(checkNotNull(reply.payload)).getString("protocolVersion")
            check(version in setOf("2025-03-26", "2025-06-18", "2025-11-25")) {
                "Неподдерживаемая версия MCP: $version"
            }
            val established = Session(version, reply.sessionId)
            exchange(request("notifications/initialized", JSONObject(), notification = true), established)
            session = established
            established
        }
    }

    fun call(name: String, args: JSONObject): JSONObject {
        val current = try {
            activeSession()
        } catch (error: Exception) {
            throw java.io.IOException("MCP initialize: ${error.message ?: error.javaClass.simpleName}", error)
        }
        fun execute(active: Session): JSONObject {
            val message = request("tools/call", JSONObject().put("name", name).put("arguments", args))
            val result = try {
                rpcResult(checkNotNull(exchange(message, active).payload))
            } catch (error: HttpFailure) {
                throw error
            } catch (error: Exception) {
                throw java.io.IOException("MCP $name: ${error.message ?: error.javaClass.simpleName}", error)
            }
            if (result.optBoolean("isError")) {
                val detail = result.optJSONArray("content")?.optJSONObject(0)?.optString("text").orEmpty()
                throw java.io.IOException("Ошибка сервиса MCP: " + detail.take(300))
            }
            val body = result.optJSONObject("structuredContent")?.takeIf { it.has("ok") && it.has("data") }
                ?: JSONObject(result.getJSONArray("content").getJSONObject(0).getString("text"))
            if (!body.optBoolean("ok")) {
                throw java.io.IOException("Не удалось получить товары: " + body.optString("error").take(300))
            }
            return body.getJSONObject("data")
        }
        return try {
            execute(current)
        } catch (error: HttpFailure) {
            if (error.status != 404 || current.id == null) throw error
            synchronized(sessionLock) {
                if (session === current) session = null
            }
            execute(activeSession())
        }
    }

    private fun rpcResult(response: JSONObject): JSONObject {
        response.optJSONObject("error")?.let {
            throw java.io.IOException("MCP ${it.optInt("code")}: ${it.optString("message").take(300)}")
        }
        return response.getJSONObject("result")
    }

    private fun exchange(message: JSONObject, active: Session?): Reply {
        val connection = endpoint.openConnection() as HttpURLConnection
        val startedAt = System.nanoTime()
        fun checkDeadline() {
            if (System.nanoTime() - startedAt >= java.util.concurrent.TimeUnit.SECONDS.toNanos(45))
                throw java.net.SocketTimeoutException("Время ожидания ответа Ленты истекло")
        }
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 12000
            connection.readTimeout = 20000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Accept", "application/json, text/event-stream")
            active?.let {
                connection.setRequestProperty("MCP-Protocol-Version", it.version)
                it.id?.let { id -> connection.setRequestProperty("Mcp-Session-Id", id) }
            }
            connection.outputStream.use { it.write(message.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            if (status !in 200..299) throw HttpFailure(status)
            val sessionId = connection.getHeaderField("Mcp-Session-Id")
            if (!message.has("id")) return Reply(null, sessionId)
            val id = message.getLong("id")
            val payload = connection.inputStream.use { input ->
                readMcpResponse(connection.contentType, input, checkDeadline = ::checkDeadline) { candidate ->
                    val rpc = runCatching { JSONObject(candidate) }.getOrNull()
                    rpc?.optLong("id", -1L) == id && (rpc.has("result") || rpc.has("error"))
                }
            }
            val response = JSONObject(payload)
            check(response.optLong("id", -1L) == id) { "Несовпадающий идентификатор ответа MCP" }
            return Reply(response, sessionId)
        } finally {
            connection.disconnect()
        }
    }
}

/**
 * MCP Streamable HTTP replies with either a JSON document or a sequence of
 * SSE events. A server is allowed to keep the SSE connection open, so we
 * return as soon as a matching JSON-RPC response arrives (without waiting for EOF).
 */
internal fun readMcpResponse(
    contentType: String?,
    input: java.io.InputStream,
    checkDeadline: () -> Unit = {},
    isReply: (String) -> Boolean = { true },
): String {
    val maxBytes = 4 * 1024 * 1024
    val isSse = contentType.orEmpty().substringBefore(';').trim()
        .equals("text/event-stream", true)
    if (!isSse) {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            checkDeadline()
            val n = input.read(buffer)
            checkDeadline()
            if (n < 0) break
            require(output.size() + n <= maxBytes) { "Ответ MCP слишком большой" }
            output.write(buffer, 0, n)
        }
        return output.toString("UTF-8")
    }

    val reader = input.bufferedReader(Charsets.UTF_8)
    val data = StringBuilder()
    var charsRead = 0
    fun completeEvent(): String? {
        if (data.isEmpty()) return null
        val payload = data.toString()
        data.clear()
        return payload.takeIf(isReply)
    }
    while (true) {
        checkDeadline()
        val buffer = StringBuilder()
        var eof = false
        while (true) {
            if (charsRead % 4096 == 0) checkDeadline()
            val ch = reader.read()
            if (ch == -1) { eof = true; break }
            require(++charsRead <= maxBytes) { "Ответ MCP слишком большой" }
            if (ch == 10) break
            buffer.append(ch.toChar())
        }
        if (buffer.isEmpty() && eof) break
        val line = buffer.toString().removeSuffix("\r")
        when {
            line.isBlank() -> completeEvent()?.let { return it }
            line.startsWith("data:") -> {
                if (data.isNotEmpty()) data.append('\n')
                data.append(line.removePrefix("data:").trimStart())
            }
        }
    }
    return completeEvent() ?: throw java.io.IOException("В ответе MCP нет JSON-RPC сообщения")
}

internal fun LentaProduct.toStored() = StoredLentaProduct(
    id, name, image, pack, parsePriceKopecks(price), priceType, ean, address, storeId, channel, fetchedAt, com.mok.buylist.sync.MutationClock.next(), isWeighted,
)

internal fun StoredLentaProduct.toProduct() = LentaProduct(
    id, name, image, pack, priceKopecks?.takeUnless { isWeighted == null && likelyLentaWeight(name, pack) }?.let { java.math.BigDecimal.valueOf(it, 2).toPlainString() }.orEmpty(),
    priceType, ean, address, storeId = storeId, channel = channel, fetchedAt = fetchedAt, isWeighted = isWeighted,
)


internal data class ProductRefreshResult(
    val hasBarcode: Boolean,
    val manualPrice: Boolean,
    val priceAvailable: Boolean,
)

/** Допускаем те же форматы EAN/UPC, что и при сохранении алиасов каталога. */
internal fun catalogBarcode(raw: String?): String? =
    raw?.trim()?.takeIf(::validProductBarcode)

/** Пустые поля ответа не затирают сведения, а цена сохраняет контекст своего магазина. */
internal fun mergeLentaDetails(existing: LentaProduct, fresh: LentaProduct, updatePrice: Boolean): LentaProduct {
    require(existing.id == fresh.id)
    val sameOutlet = existing.address == fresh.address && existing.storeId == fresh.storeId && existing.channel == fresh.channel
    if (sameOutlet && fresh.fetchedAt > 0 && existing.fetchedAt > fresh.fetchedAt) return existing
    fun String.usableOr(old: String) = takeUnless { it.isBlank() || it == "null" } ?: old
    val metadata = existing.copy(
        name = fresh.name.usableOr(existing.name),
        image = fresh.image.usableOr(existing.image),
        pack = fresh.pack.usableOr(existing.pack),
        ean = catalogBarcode(fresh.ean) ?: catalogBarcode(existing.ean).orEmpty(),
        isWeighted = fresh.isWeighted ?: existing.isWeighted,
    )
    if (fresh.isWeighted != null && fresh.isWeighted != existing.isWeighted &&
        (existing.isWeighted != null || fresh.isWeighted == true || parsePriceKopecks(fresh.price) != null)) {
        // Нельзя сохранять старую цену с новой единицей измерения.
        return metadata.copy(price = fresh.price, priceType = fresh.priceType,
            address = fresh.address, storeId = fresh.storeId, channel = fresh.channel, fetchedAt = fresh.fetchedAt)
    }
    // Keep an old offer with its original branch and timestamp; do not
    // relabel it as a quote for a new branch whose price is missing.
    if (!updatePrice || parsePriceKopecks(fresh.price) == null || (existing.isWeighted == true && fresh.isWeighted != true)) return metadata
    return metadata.copy(price = fresh.price, priceType = fresh.priceType,
        address = fresh.address, storeId = fresh.storeId, channel = fresh.channel, fetchedAt = fresh.fetchedAt)
}

/** Базовая цена весового товара не равна цене килограмма. */
internal fun lentaCatalogPrice(price: String, pricePerKg: String, weighted: Boolean, baseGrams: Long): String {
    if (!weighted) return price.takeIf { parsePriceKopecks(it) != null }.orEmpty()
    if (parsePriceKopecks(pricePerKg) != null) return pricePerKg
    val kopecks = parsePriceKopecks(price) ?: return ""
    if (baseGrams <= 0) return ""
    return java.math.BigDecimal.valueOf(kopecks, 2).multiply(java.math.BigDecimal.valueOf(1000))
        .divide(java.math.BigDecimal.valueOf(baseGrams), 2, java.math.RoundingMode.HALF_UP).toPlainString()
}

private val looseGoodsPattern = Regex("""(?iu)(?:весов\p{L}*|развес\p{L}*|(?<![\p{L}\p{N}])вес(?!\p{L}))""")
private val fixedCountPattern = Regex("""(?iu)(?<![\p{L}\p{N}])\d+\s*(?:шт\.?|штук[аи]?|рулон(?:а|ов)?)(?!\p{L})""")
private val fixedSmallPackPattern = Regex("""(?iu)(?<![\p{L}\p{N}.,])\d+(?:[.,]\d+)?\s*(?:мл|гр\.?|г)(?![\p{L}\p{N}])""")

internal fun hasFixedCount(name: String, pack: String): Boolean =
    fixedCountPattern.containsMatchIn(pack) || fixedCountPattern.containsMatchIn(name)

/** Пустое поле упаковки не означает развес: фасовка часто указана в названии. */
internal fun likelyLentaWeight(name: String, pack: String): Boolean {
    if (looseGoodsPattern.containsMatchIn(name) || looseGoodsPattern.containsMatchIn(pack)) return true
    if (hasFixedCount(name, pack) || fixedSmallPackPattern.containsMatchIn(name)) return false
    return pack.isBlank() || pack.equals("null", ignoreCase = true)
}
