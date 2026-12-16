package com.mok.buylist.data

import android.content.Context
import androidx.glance.appwidget.updateAll
import androidx.room.withTransaction
import androidx.room.InvalidationTracker
import android.util.Log
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.mok.buylist.sync.BackupCodec
import com.mok.buylist.sync.BackupContents
import com.mok.buylist.sync.Snapshot
import com.mok.buylist.sync.SyncCodec
import com.mok.buylist.sync.SyncFormatException
import com.mok.buylist.sync.SyncArchive
import com.mok.buylist.sync.SyncItem
import com.mok.buylist.sync.SyncMerge
import com.mok.buylist.sync.SharedCatalog
import com.mok.buylist.sync.SyncTomb
import com.mok.buylist.sync.SyncUser
import com.mok.buylist.sync.TombKind
import com.mok.buylist.widget.ShoppingWidget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID


/** Как долго после обмена его можно отменить. */
const val UNDO_WINDOW_MILLIS = 10L * 60 * 1000

/** Что изменилось после обмена, для сообщения пользователю. */
data class SyncSummary(val items: Int, val archives: Int) {
    operator fun plus(other: SyncSummary) =
        SyncSummary(items + other.items, archives + other.archives)
}

data class RepeatItemsResult(val added: Int, val skipped: Int)

data class ScannedPurchaseResult(val item: ShoppingItem, val impulsive: Boolean)

internal data class MagnitSavedProduct(val key: String, val storeId: String,
    val custom: CustomProduct? = null, val lenta: LentaProduct? = null)

class ShoppingRepository(
    private val context: Context,
    private val db: AppDatabase,
    private val profile: UserProfile,
    private val workspaceCatalog: LentaCatalog? = null,
    private val accountId: String? = null,
    private val scopeId: String = "",
    private val storageNamespace: String? = null,
) {
    private val dao = db.shoppingDao(scopeId)
    private val catalog: LentaCatalog
        get() = workspaceCatalog ?: (context.applicationContext as com.mok.buylist.ShoppingApp).localCatalog
    private fun selectedLentaAddress(): String = catalog.address.value
    internal fun observeLatestOutletPrices(provider: String, outletId: String): Flow<List<OutletPriceObservation>> =
        dao.observeLatestOutletPrices(provider, outletId)
    private fun selectedMagnitOutlet(): String {
        val app = context.applicationContext as com.mok.buylist.ShoppingApp
        return app.catalogSearchSettings.forAccount(accountId).value.magnitStoreCode
    }
    internal suspend fun pendingOutletPrices(limit: Int = 200, offset: Int = 0): List<OutletPriceObservation> =
        dao.pendingOutletPrices(limit, offset)
    internal suspend fun outletPrices(provider: String, outletId: String): List<OutletPriceObservation> =
        latestOutletObservations(dao.getOutletPrices(provider, outletId), provider, outletId)
    internal suspend fun applyOutletPrices(confirmed: List<OutletPriceObservation>, remote: List<OutletPriceObservation>, address: String) = db.withTransaction {
        // Both inputs contain authoritative server rows, not optimistic uploads.
        val rows = (remote + confirmed).distinctBy { it.observationKey() }
        val changed = rows.map { it.copy(synced = true) }.filter { row ->
            dao.getOutletObservation(row.provider, row.outletId, row.productKey, row.observedAt) != row
        }
        if (changed.isNotEmpty()) dao.upsertOutletPrices(changed)
        val latest = rows.filter { it.provider == "lenta" }
            .groupBy { Triple(it.outletId, it.productKey, it.weighted) }
            .mapValues { (_, offers) -> offers.maxBy { it.observedAt } }
        if (latest.isEmpty() || address.isBlank()) return@withTransaction
        val remoteByProduct = remote.filter { it.provider == "lenta" }.groupBy { it.productKey }
        for (product in dao.getLentaProducts()) {
            if (address.isBlank()) continue
            val weighted = product.isWeighted ?: continue
            val offer = if (product.address == address && product.channel == "locc" && product.storeId > 0) {
                latest[Triple(product.storeId.toString(), "lenta:" + product.id, weighted)]
            } else {
                remoteByProduct["lenta:" + product.id].orEmpty().filter { it.weighted == weighted }
                    .groupBy { it.outletId }.values.singleOrNull()?.maxByOrNull { it.observedAt }
            } ?: continue
            if (offer.outletId.toLongOrNull() == null) continue
            if (product.address != address || product.storeId.toString() != offer.outletId ||
                product.priceKopecks == null || offer.observedAt > product.fetchedAt) {
                dao.upsertLentaProduct(product.copy(priceKopecks = offer.priceKopecks, priceType = offer.priceType,
                    fetchedAt = offer.observedAt, address = address, storeId = offer.outletId.toLong(), channel = "locc"))
            }
        }
    }
    internal suspend fun outletScopes(address: String, magnitOutlet: String): Set<Pair<String, String>> {
        val products = dao.getLentaProducts()
        val scopes = products.filter { address.isNotBlank() && it.address == address && it.channel == "locc" && it.storeId > 0L }
            .mapTo(hashSetOf()) { "lenta" to it.storeId.toString() }
        if (address.isNotBlank() && scopes.isEmpty()) {
            val product = products.firstOrNull()
            if (product != null) {
                try {
                    val resolved = catalog.details(product.toProduct().copy(address = address, storeId = 0))
                    if (resolved.storeId > 0 && selectedLentaAddress() == address) {
                        scopes.add("lenta" to resolved.storeId.toString())
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Retry on the next synchronization; do not use another outlet.
                }
            }
        }
        if (magnitOutlet.isNotBlank()) scopes.add("magnit" to magnitOutlet)
        return scopes
    }
    fun observeItems(): Flow<List<ShoppingItem>> = dao.observeItems()
    fun observeCustomProducts(): Flow<List<CustomProduct>> = dao.observeCustomProducts()
    fun observeStores(): Flow<List<ShoppingStore>> = combine(dao.observeStores(), dao.observeStoreProducts(), ::standardStoreDirectory)

    suspend fun renameStore(id: String, rawName: String): String? = db.withTransaction {
        if (id == lentaStoreId()) return@withTransaction "Магазин Лента нельзя переименовать"
        val name = normalizeName(rawName)
        if (name.isBlank() || name.length > 100) return@withTransaction "Название должно содержать от 1 до 100 символов"
        val stores = dao.getStores()
        val store = stores.firstOrNull { it.id == id && !it.deleted }
            ?: if (ensureStoreAvailable(id)) dao.getStores().firstOrNull { it.id == id && !it.deleted }
                ?: return@withTransaction "Магазин не найден"
            else return@withTransaction "Магазин не найден"
        if (stores.any { it.id != id && !it.deleted && it.nameKey == nameKeyOf(name) } ||
            nameKeyOf(name) == nameKeyOf("Лента"))
            return@withTransaction "Такой магазин уже существует"
        dao.upsertStore(store.copy(name = name, nameKey = nameKeyOf(name),
            updatedAt = maxOf(com.mok.buylist.sync.MutationClock.next(), store.updatedAt + 1)))
        null
    }

    suspend fun deleteStore(id: String): String? = db.withTransaction {
        if (id == lentaStoreId()) return@withTransaction "Магазин Лента нельзя удалить"
        val store = dao.getStores().firstOrNull { it.id == id && !it.deleted }
            ?: if (ensureStoreAvailable(id)) dao.getStores().firstOrNull { it.id == id && !it.deleted }
                ?: return@withTransaction "Магазин не найден"
            else return@withTransaction "Магазин не найден"
        // Close only this store's memberships. Keep UUIDs and the last manual
        // price for explicit restoration, historical purchases and sync.
        val at = maxOf(com.mok.buylist.sync.MutationClock.next(), store.updatedAt + 1)
        dao.upsertStore(store.copy(deleted = true, updatedAt = at))
        dao.upsertStoreProducts(retiredStoreMemberships(dao.getStoreProducts(), at) { it.storeId == id })
        null
    }

    /** Materialize a previously displayed standard entry only on an explicit write. */
    private suspend fun ensureStoreAvailable(id: String): Boolean {
        if (id == lentaStoreId()) { ensureLentaStore(com.mok.buylist.sync.MutationClock.next()); return true }
        val stores = dao.getStores()
        if (stores.any { it.id == id && !it.deleted }) return true
        val name = STANDARD_CHAINS.firstOrNull { stableStoreId(it) == id } ?: return false
        if (stores.any { it.id == id || it.nameKey == nameKeyOf(name) }) return false
        if ("store:$id" in currentCatalogRedirects()) return false
        dao.upsertStore(ShoppingStore(id, name, updatedAt = com.mok.buylist.sync.MutationClock.next()))
        return true
    }

    /** A store is created explicitly, never as a side effect of typing in checkout. */
    suspend fun createStore(rawName: String): ShoppingStore? = db.withTransaction {
        val name = normalizeName(rawName)
        if (name.isBlank() || name.length > 100) return@withTransaction null
        if (nameKeyOf(name) == nameKeyOf("Лента"))
            return@withTransaction ShoppingStore(lentaStoreId(), "Лента", updatedAt = 0L)
        resolveOrCreateStore(name, com.mok.buylist.sync.MutationClock.next())
    }

    /** A merged store name resolves to its surviving ID, never resurrecting the old row. */
    private suspend fun resolveOrCreateStore(name: String, at: Long): ShoppingStore? {
        val stores = dao.getStores()
        val key = nameKeyOf(name)
        val redirects = currentCatalogRedirects()
        val known = (if (STANDARD_CHAINS.any { nameKeyOf(it) == key })
            preferredChainStore(name, stores, dao.getStoreProducts())
            else stores.firstOrNull { !it.deleted && it.nameKey == key })
            ?: stores.firstOrNull { it.nameKey == key && "store:${it.id}" in redirects }
            ?: stores.filter { it.deleted && it.nameKey == key }.maxByOrNull { it.updatedAt }
        val id = known?.id ?: stableStoreId(name)
        val redirected = redirects["store:$id"]?.removePrefix("store:")
        if (redirected != null) return stores.firstOrNull { it.id == redirected && !it.deleted }
        if (known != null && !known.deleted) return known
        val prior = stores.firstOrNull { it.id == id }
        return ShoppingStore(id, name, updatedAt = maxOf(at, (prior?.updatedAt ?: 0L) + 1)).also { dao.upsertStore(it) }
    }

    /** Purchase forms resolve an existing store; creation is an explicit separate action. */
    private suspend fun activePurchaseStore(name: String, at: Long): ShoppingStore? {
        val key = nameKeyOf(name)
        if (key == nameKeyOf("Лента")) {
            ensureLentaStore(at)
            return ShoppingStore(lentaStoreId(), "Лента", updatedAt = at)
        }
        val rows = dao.getStores()
        val chain = STANDARD_CHAINS.firstOrNull { nameKeyOf(it) == key }
        if (chain != null) {
            preferredChainStore(chain, rows, dao.getStoreProducts())?.let { return it }
            val id = stableStoreId(chain)
            return if (ensureStoreAvailable(id)) dao.getStores().firstOrNull { it.id == id && !it.deleted } else null
        }
        return rows.firstOrNull { !it.deleted && it.nameKey == key }
    }

    /** Explicit store price, then current Lenta offer for Lenta only, then purchase history. */
    suspend fun latestStorePrice(productKey: String, storeId: String,
        excludedEventId: String? = null): Long? = db.withTransaction {
        if (productKey.isBlank() || storeId.isBlank()) return@withTransaction null
        val stores = dao.getStores()
        val lentaProducts = dao.getLentaProducts().map { it.toProduct() }
        val custom = dao.getCustomProducts()
        val links = dao.getStoreProducts()
        val redirects = currentCatalogRedirects()
        val aliases = receiptAwareCatalogIdentities(lentaProducts, custom,
            dao.getProductBarcodes(), dao.getCustomProductBarcodes(), redirects,
            links, standardStoreDirectory(stores, links))
        fun canonical(key: String) = aliases[key] ?: key
        val key = canonical(productKey)
        val matchingLenta = lentaProducts.filter { canonical("lenta:${it.id}") == key }
        val matchingCustom = custom.filter { !it.deleted && canonical(customKey(it.id)) == key }
        val units = (matchingLenta.mapNotNull { it.isWeighted } + matchingCustom.map { it.isWeighted }).distinct()
        if (units.size > 1) return@withTransaction null
        val weighted = units.singleOrNull()
        fun canonicalStore(id: String) = redirects["store:$id"]?.removePrefix("store:") ?: id
        val targetStore = canonicalStore(storeId)
        if (targetStore != lentaStoreId() && stores.none { it.id == targetStore && !it.deleted }) return@withTransaction null
        val membership = links.filter { !it.deleted && canonicalStore(it.storeId) == targetStore && canonical(it.productKey) == key }
        val saved = savedStoreQuote(membership.filter { it.priceKopecks != null }
            .maxWithOrNull(compareBy<StoreProduct> { it.updatedAt }.thenBy { it.productKey }))
        val isMagnit = stores.any { it.id == targetStore && !it.deleted && it.nameKey == nameKeyOf(MAGNIT_STORE_NAME) }
        val outlet = when {
            isMagnit && membership.isNotEmpty() -> {
                val selected = selectedMagnitOutlet()
                latestCompatibleOutletQuote(dao.getOutletPrices("magnit", selected)
                    .filter { canonical(it.productKey) == key }, "magnit", selected, weighted)
            }
            targetStore == lentaStoreId() -> latestLentaQuote(matchingLenta, selectedLentaAddress(), weighted)
            else -> null
        }
        chooseStoreQuote(isMagnit, saved, outlet, null)?.let { return@withTransaction it.priceKopecks }
        val receipts = dao.getBought().mapNotNull { decodePurchaseEvent(it.purchaseEvent) } +
            dao.getArchives().flatMap { archive -> archive.events.mapNotNull(::decodePurchaseEvent) }
        lastStorePurchasePrice(receipts, productKey, targetStore, aliases, excludedEventId, redirects, weighted)
    }

    fun observeStoreProducts(): Flow<List<StoreProduct>> = dao.observeStoreProducts()

    /**
     * Create a catalog entry directly inside a store. It must not add a planned
     * shopping-list item; catalog management and shopping are separate actions.
     */
    suspend fun createCustomForStore(
        storeId: String, rawName: String, rawBarcode: String,
        storePrice: Long?, isWeighted: Boolean,
    ): String? = db.withTransaction {
        val name = normalizeName(rawName)
        val barcode = rawBarcode.trim()
        if (name.isBlank() || name.length > MAX_CUSTOM_PRODUCT_NAME_LENGTH)
            return@withTransaction null
        if (barcode.isNotEmpty() && !validProductBarcode(barcode)) return@withTransaction null
        if (storePrice != null && storePrice < 0) return@withTransaction null
        if (!ensureStoreAvailable(storeId)) return@withTransaction null
        val custom = dao.getCustomProducts()
        val lenta = dao.getLentaProducts().map { it.toProduct() }
        val ownCodes = dao.getCustomProductBarcodes()
        val lentaCodes = dao.getProductBarcodes()
        val matches = CatalogBarcodeIndex(custom, lenta, ownCodes, lentaCodes).exact(barcode)
        val identities = sharedCatalogIdentities(lenta, custom, lentaCodes, ownCodes, currentCatalogRedirects())
        val existing = uniqueBarcodeProductKey(matches, identities)
        if (matches.isNotEmpty() && existing == null) return@withTransaction null
        if (existing != null) {
            val unit = if (existing.startsWith("lenta:"))
                lenta.firstOrNull { "lenta:${it.id}" == existing }?.isWeighted
            else custom.firstOrNull { customKey(it.id) == existing && !it.deleted }?.isWeighted
            if (unit != isWeighted) return@withTransaction null
        }
        val now = com.mok.buylist.sync.MutationClock.next()
        val key = existing ?: customKey(CustomProduct(
            id = UUID.randomUUID().toString(), name = name, barcode = barcode,
            updatedAt = now, isWeighted = isWeighted,
        ).also { product ->
            dao.upsertCustomProduct(product)
            if (barcode.isNotBlank()) dao.upsertCustomProductBarcode(CustomProductBarcode(product.id, barcode, now))
        }.id)
        // The global product survives store deletion. Only the store-price link is added.
        if (saveStoreProduct(storeId, key, storePrice) != null) return@withTransaction null
        key
    }

    /** Explicit selection imports a remote identity without assuming an EAN or name match. */
    internal suspend fun saveMagnitProduct(remote: MagnitProduct): MagnitSavedProduct? = db.withTransaction {
        val name = normalizeName(remote.name)
        if (name.isBlank() || name.length > MAX_CUSTOM_PRODUCT_NAME_LENGTH) return@withTransaction null
        val now = com.mok.buylist.sync.MutationClock.next()
        val redirects = currentCatalogRedirects()
        // Selecting an actual provider product is explicit consent to use its store.
        // Restore only the selected source's store; passive searching never revives one.
        val store = resolveOrCreateStore(MAGNIT_STORE_NAME, now)
            ?: error("Не удалось восстановить магазин Магнит")
        val originalKey = customKey(remote.catalogId)
        val key = redirects[originalKey] ?: originalKey
        val saved = when {
            key.startsWith("lenta:") -> {
                val id = key.removePrefix("lenta:").toLongOrNull() ?: return@withTransaction null
                val product = dao.findLentaProduct(id)?.toProduct() ?: return@withTransaction null
                require(product.isWeighted == null || product.isWeighted == remote.isWeighted) { "Единица измерения товара изменилась" }
                MagnitSavedProduct(key, store.id, lenta = product)
            }
            key.startsWith("custom:") -> {
                val id = key.removePrefix("custom:")
                val existing = dao.getCustomProducts().firstOrNull { it.id == id }
                // Follow a confirmed merge; never recreate a redirected product.
                if (key != originalKey && (existing == null || existing.deleted)) return@withTransaction null
                require(existing == null || existing.isWeighted == remote.isWeighted) { "Единица измерения товара изменилась" }
                val product = when {
                    existing == null -> CustomProduct(id = id, name = name, updatedAt = now, isWeighted = remote.isWeighted)
                    existing.deleted -> existing.copy(deleted = false, updatedAt = maxOf(now, existing.updatedAt + 1))
                    existing.isWeighted && remote.isWeighted && existing.name != name &&
                        receiptCatalogNamesMatch(existing.name, name, true) -> existing.copy(name = name, updatedAt = maxOf(now, existing.updatedAt + 1))
                    else -> existing
                }
                if (product != existing) dao.upsertCustomProduct(product)
                MagnitSavedProduct(key, store.id, custom = product)
            }
            else -> return@withTransaction null
        }
        // The source price belongs to this store, never to the generic estimate or Lenta.
        // A missing price is unknown; do not overwrite a known explicit price with it.
        val existingLink = dao.getStoreProducts().firstOrNull { it.storeId == store.id &&
            it.productKey == saved.key }
        if (existingLink?.deleted != false) {
            linkForConfirmedPurchase(store.id, saved.key, now, existingLink)?.let { dao.upsertStoreProduct(it) }
        }
        magnitOutletObservation(remote)?.let { dao.insertOutletPrice(it) }
        saved
    }

    /** Refresh an existing Magnit link only; never recreate a deleted product or store. */
    internal suspend fun refreshMagnitPrice(productKey: String, remote: MagnitProduct): String? = db.withTransaction {
        val redirects = currentCatalogRedirects()
        val key = redirects[productKey] ?: productKey
        if (magnitArticleForProduct(key, redirects) != remote.externalId)
            return@withTransaction "Артикул товара изменился"
        val product = dao.getCustomProducts().firstOrNull { customKey(it.id) == key && !it.deleted }
        val lentaProduct = key.takeIf { it.startsWith("lenta:") }?.removePrefix("lenta:")?.toLongOrNull()
            ?.let { dao.findLentaProduct(it) }
        val weighted = product?.isWeighted ?: lentaProduct?.isWeighted ?: return@withTransaction "Товар не найден"
        if (weighted != remote.isWeighted) return@withTransaction "Единица измерения товара изменилась"
        val price = remote.priceKopecks ?: return@withTransaction "Цена Магнита недоступна"
        val stores = dao.getStores().filter { !it.deleted && it.nameKey == nameKeyOf(MAGNIT_STORE_NAME) }
        val aliases = sharedCatalogIdentities(dao.getLentaProducts().map { it.toProduct() }, dao.getCustomProducts(),
            dao.getProductBarcodes(), dao.getCustomProductBarcodes(), redirects)
        val canonical = aliases[key] ?: key
        val linkedStores = dao.getStoreProducts().filter { !it.deleted && (aliases[it.productKey] ?: it.productKey) == canonical }
            .mapTo(HashSet()) { it.storeId }
        val store = stores.filter { it.id in linkedStores }.singleOrNull()
            ?: return@withTransaction "Товар не связан с одним магазином Магнит"
        val observation = magnitOutletObservation(remote) ?: return@withTransaction "Не удалось определить филиал и время цены"
        dao.insertOutletPrice(observation)
        val catalogName = normalizeName(remote.name)
        if (product != null && product.isWeighted && catalogName.length in 1..MAX_CUSTOM_PRODUCT_NAME_LENGTH && product.name != catalogName &&
            receiptCatalogNamesMatch(product.name, catalogName, true)) {
            dao.upsertCustomProduct(product.copy(name = catalogName,
                updatedAt = maxOf(com.mok.buylist.sync.MutationClock.next(), product.updatedAt + 1)))
        }
        null
    }

    suspend fun saveStoreProduct(storeId: String, productKey: String, price: Long?): String? =
        db.withTransaction {
            if (storeId.isBlank() || productKey.isBlank()) return@withTransaction "Выберите магазин и товар"
            if (price != null && price < 0) return@withTransaction "Некорректная цена"
            val available = ensureStoreAvailable(storeId)
            if (!available) return@withTransaction "Магазин не найден"
            val valid = if (productKey.startsWith("custom:")) {
                dao.getCustomProducts().any { it.id == productKey.removePrefix("custom:") && !it.deleted }
            } else if (productKey.startsWith("lenta:")) {
                dao.getLentaProducts().any { it.id.toString() == productKey.removePrefix("lenta:") }
            } else false
            if (!valid) return@withTransaction "Товар не найден"
            val aliases = sharedCatalogIdentities(dao.getLentaProducts().map { it.toProduct() }, dao.getCustomProducts(),
                dao.getProductBarcodes(), dao.getCustomProductBarcodes(), currentCatalogRedirects())
            val canonical = aliases[productKey] ?: productKey
            val matching = dao.getStoreProducts().filter { it.storeId == storeId &&
                (aliases[it.productKey] ?: it.productKey) == canonical }
            val now = maxOf(com.mok.buylist.sync.MutationClock.next(), (matching.maxOfOrNull { it.updatedAt } ?: 0L) + 1)
            // Keep availability links; update all active aliases consistently.
            matching.filterNot { it.deleted }.forEach {
                dao.upsertStoreProduct(it.copy(priceKopecks = price, updatedAt = now))
            }
            dao.upsertStoreProduct(StoreProduct(storeId, productKey, price, now))
            null
        }

    /**
     * A confirmed purchase makes the product available at its chosen store.
     * Store catalog prices are edited separately and MUST NOT be overwritten
     * by the price of a single receipt.
     * Called inside the purchase / amendment Room transaction.
     */
    private suspend fun attachBoughtProductToStore(
        storeId: String, productKey: String, at: Long,
    ) {
        if (storeId.isBlank() || productKey.isBlank()) return
        val redirects = currentCatalogRedirects()
        val targetStore = redirects["store:$storeId"]?.removePrefix("store:") ?: storeId
        val targetProduct = redirects[productKey] ?: productKey
        if (targetStore != lentaStoreId() && dao.getStores().none { it.id == targetStore && !it.deleted }) return
        if (targetProduct.startsWith("custom:") &&
            dao.getCustomProducts().none { customKey(it.id) == targetProduct && !it.deleted }) return
        val identities = sharedCatalogIdentities(dao.getLentaProducts().map { it.toProduct() }, dao.getCustomProducts(),
            dao.getProductBarcodes(), dao.getCustomProductBarcodes(), redirects)
        val canonical = identities[targetProduct] ?: targetProduct
        val matching = dao.getStoreProducts().filter {
            it.storeId == targetStore && (identities[it.productKey] ?: it.productKey) == canonical
        }
        if (matching.any { !it.deleted }) return
        val existing = matching.maxByOrNull { it.updatedAt }
        val linkKey = existing?.productKey ?: canonical
        linkForConfirmedPurchase(targetStore, linkKey, at, existing)?.let { dao.upsertStoreProduct(it) }
    }

    suspend fun removeStoreProduct(storeId: String, productKey: String): String? = db.withTransaction {
        if (storeId == lentaStoreId() && productKey.startsWith("lenta:")) return@withTransaction "Для товара каталога сбросьте ручную цену"
        val aliases = sharedCatalogIdentities(dao.getLentaProducts().map { it.toProduct() }, dao.getCustomProducts(),
            dao.getProductBarcodes(), dao.getCustomProductBarcodes(), currentCatalogRedirects())
        val canonical = aliases[productKey] ?: productKey
        if (storeId == lentaStoreId() && canonical.startsWith("lenta:"))
            return@withTransaction "Для товара каталога сбросьте ручную цену"
        val existing = dao.getStoreProducts().filter {
            it.storeId == storeId && !it.deleted && (aliases[it.productKey] ?: it.productKey) == canonical
        }
        if (existing.isEmpty()) return@withTransaction "Товар не найден"
        val now = maxOf(com.mok.buylist.sync.MutationClock.next(), existing.maxOf { it.updatedAt } + 1)
        existing.forEach { dao.upsertStoreProduct(it.copy(deleted = true, updatedAt = now)) }
        null
    }

    fun observeCustomBarcodes(): Flow<List<CustomProductBarcode>> = dao.observeCustomProductBarcodes()

    suspend fun editCustomProduct(id: String, rawName: String): String? = db.withTransaction {
        val name = normalizeName(rawName).take(MAX_CUSTOM_PRODUCT_NAME_LENGTH)
        if (name.isEmpty()) return@withTransaction "Введите название"
        val row = dao.getCustomProducts().firstOrNull { it.id == id && !it.deleted }
            ?: return@withTransaction "Товар не найден"
        val now = maxOf(com.mok.buylist.sync.MutationClock.next(), row.updatedAt + 1)
        dao.upsertCustomProduct(row.copy(name = name, updatedAt = now))
        // Keep the planned shopping list label consistent with the catalog.
        dao.getItems().filter { it.customProductId == id }.forEach { item ->
            dao.updateItem(item.copy(name = name, updatedAt = now))
        }
        null
    }

    /** Estimated price is catalog metadata, never a purchase event. */
    suspend fun updateCustomEstimatedPrice(id: String, priceKopecks: Long?): String? =
        db.withTransaction {
            if (priceKopecks != null && priceKopecks < 0) return@withTransaction "Некорректная цена"
            val product = dao.getCustomProducts().firstOrNull { it.id == id && !it.deleted }
                ?: return@withTransaction "Товар не найден"
            dao.upsertCustomProduct(product.copy(
                estimatedPriceKopecks = priceKopecks,
                updatedAt = maxOf(com.mok.buylist.sync.MutationClock.next(), product.updatedAt + 1),
            ))
            null
        }

    /**
     * Edit a custom product in one Room transaction so name and estimated price
     * are saved atomically and synced using the same updatedAt revision.
     */
    suspend fun updateCustomProductDetails(
        id: String, rawName: String, estimatedPriceKopecks: Long?, isWeighted: Boolean,
    ): String? = db.withTransaction {
        val name = normalizeName(rawName)
        if (name.isEmpty()) return@withTransaction "Введите название"
        if (name.length > MAX_CUSTOM_PRODUCT_NAME_LENGTH)
            return@withTransaction "Максимум $MAX_CUSTOM_PRODUCT_NAME_LENGTH символов"
        if (estimatedPriceKopecks != null && estimatedPriceKopecks < 0)
            return@withTransaction "Некорректная цена"
        val row = dao.getCustomProducts().firstOrNull { it.id == id && !it.deleted }
            ?: return@withTransaction "Товар не найден"
        if (row.name == name && row.estimatedPriceKopecks == estimatedPriceKopecks && row.isWeighted == isWeighted)
            return@withTransaction null
        val now = maxOf(com.mok.buylist.sync.MutationClock.next(), row.updatedAt + 1)
        dao.upsertCustomProduct(row.copy(name = name,
            estimatedPriceKopecks = estimatedPriceKopecks, isWeighted = isWeighted, updatedAt = now))
        if (row.isWeighted != isWeighted) {
            dao.getItems().filter { it.customProductId == id && !it.deleted }.forEach { item ->
                dao.updateItem(item.copy(weightGrams = if (isWeighted) item.weightGrams ?: 1000 else null,
                    updatedAt = now))
            }
        }
        if (row.name != name) {
            dao.getItems().filter { it.customProductId == id && !it.deleted }.forEach { item ->
                dao.updateItem(item.copy(name = name, updatedAt = now))
            }
        }
        null
    }

    suspend fun deleteCustomProduct(id: String): Boolean = db.withTransaction {
        val row = dao.getCustomProducts().firstOrNull { it.id == id && !it.deleted }
            ?: return@withTransaction false
        val at = maxOf(com.mok.buylist.sync.MutationClock.next(), row.updatedAt + 1)
        dao.upsertCustomProduct(row.copy(deleted = true, updatedAt = at))
        dao.upsertStoreProducts(retiredStoreMemberships(dao.getStoreProducts(), at) { it.productKey == customKey(id) })
        true
    }

    suspend fun changeCustomBarcode(id: String, previous: String?, rawCode: String?): String? = db.withTransaction {
        val product = dao.getCustomProducts().firstOrNull { it.id == id && !it.deleted }
            ?: return@withTransaction "Товар не найден"
        val code = rawCode?.trim().orEmpty()
        if (code.isNotEmpty() && !validProductBarcode(code))
            return@withTransaction "Некорректный штрихкод"
        val rows = dao.getCustomProductBarcodes()
        val old = previous?.let { key -> rows.firstOrNull {
            it.productId == id && it.code == key && !it.deleted
        } }
        if (previous != null && old == null) return@withTransaction "Штрихкод не найден"
        if (previous == code) return@withTransaction null
        if (code.isNotEmpty()) {
            val products = dao.getCustomProducts()
            val activeMatches = CatalogBarcodeIndex(products, emptyList(), rows, emptyList()).exact(code)
            val used = activeMatches.any { it != customKey(id) }
            // Cross-source duplicates are allowed and become an alias for one
            // shared product. Within one catalog the same code must be unique.
            if (used) return@withTransaction "Штрихкод принадлежит другому товару общего каталога. Добавьте этот товар в нужный магазин."
            if (customKey(id) in activeMatches)
                return@withTransaction "Штрихкод уже добавлен"
        }
        val now = com.mok.buylist.sync.MutationClock.next()
        if (old != null) dao.upsertCustomProductBarcode(old.copy(
            updatedAt = maxOf(now, old.updatedAt + 1), deleted = true))
        if (code.isNotEmpty()) {
            val earlier = rows.firstOrNull { it.productId == id && it.code == code }
            dao.upsertCustomProductBarcode(CustomProductBarcode(id, code,
                maxOf(now, (earlier?.updatedAt ?: 0) + 1)))
        }
        // Legacy barcode stays immutable for old synced devices, except when
        // it is explicitly removed: the alias tombstone wins for v10 peers.
        if (code.isNotEmpty() && product.barcode.isBlank())
            dao.upsertCustomProduct(product.copy(barcode = code,
                updatedAt = maxOf(now, product.updatedAt + 1)))
        null
    }


    /**
     * A product with the same barcode from Lenta is reused rather than copied.
     * Ambiguous barcode matches are not automatically merged.
     */
    suspend fun addManualProduct(
        rawName: String,
        rawBarcode: String = "",
        estimatedPriceKopecks: Long? = null,
        isWeighted: Boolean = false,
    ): Boolean {
        if (estimatedPriceKopecks != null && estimatedPriceKopecks < 0) return false
        val name = normalizeName(rawName).take(MAX_CUSTOM_PRODUCT_NAME_LENGTH)
        val code = rawBarcode.trim()
        if (name.isEmpty() || (code.isNotEmpty() && !validProductBarcode(code))) return false
        if (code.isNotEmpty()) {
            val lentaIds = dao.getProductBarcodes().asSequence()
                .filter { !it.deleted && it.code == code }.map { it.productId }.toSet()
            val matchedLenta = dao.getLentaProducts().filter { it.id in lentaIds || it.ean == code }
            val customIds = dao.getCustomProductBarcodes().filter { !it.deleted && it.code == code }
                .mapTo(HashSet()) { it.productId }
            val matchedCustom = dao.getCustomProducts().filter { !it.deleted &&
                (it.id in customIds || (it.barcode == code && dao.getCustomProductBarcodes()
                    .none { alias -> alias.productId == it.id && alias.code == code && alias.deleted })) }
            if (matchedCustom.size == 1) {
                val saved = matchedCustom.single()
                if ((estimatedPriceKopecks != null && estimatedPriceKopecks != saved.estimatedPriceKopecks) ||
                    (isWeighted && !saved.isWeighted))
                    dao.upsertCustomProduct(saved.copy(
                        estimatedPriceKopecks = estimatedPriceKopecks ?: saved.estimatedPriceKopecks,
                        isWeighted = saved.isWeighted || isWeighted,
                        updatedAt = maxOf(com.mok.buylist.sync.MutationClock.next(), saved.updatedAt + 1)))
                return addCustomToList(if (isWeighted && !saved.isWeighted)
                    saved.copy(isWeighted = true) else saved)
            }
            if (matchedCustom.size > 1 || matchedLenta.size > 1) return false
            // Without a user-specific price reuse the known Lenta product.
            // With one, create a personal alias so the estimate has a durable home;
            // its barcode still resolves to the same shared product identity.
            if (matchedLenta.size == 1 && estimatedPriceKopecks == null && !isWeighted)
                return addProduct(matchedLenta.single().toProduct())
        }
        val existing = dao.getCustomProducts().filter { !it.deleted && nameKeyOf(it.name) == nameKeyOf(name) }
        if (existing.size == 1) {
            val saved = existing.single()
            if (code.isNotEmpty() && saved.barcode.isNotEmpty() && saved.barcode != code) return false
            if (code.isNotEmpty() && saved.barcode.isEmpty()) {
                val updated = saved.copy(barcode = code, updatedAt = com.mok.buylist.sync.MutationClock.next(),
                    estimatedPriceKopecks = estimatedPriceKopecks ?: saved.estimatedPriceKopecks,
                    isWeighted = saved.isWeighted || isWeighted)
                dao.upsertCustomProduct(updated)
                dao.upsertCustomProductBarcode(CustomProductBarcode(updated.id, code, updated.updatedAt))
                return addCustomToList(updated)
            }
            if ((estimatedPriceKopecks != null && estimatedPriceKopecks != saved.estimatedPriceKopecks) ||
                (isWeighted && !saved.isWeighted)) {
                dao.upsertCustomProduct(saved.copy(
                    estimatedPriceKopecks = estimatedPriceKopecks ?: saved.estimatedPriceKopecks,
                    isWeighted = saved.isWeighted || isWeighted,
                    updatedAt = maxOf(com.mok.buylist.sync.MutationClock.next(), saved.updatedAt + 1)))
            }
            return addCustomToList(if (isWeighted && !saved.isWeighted)
                saved.copy(isWeighted = true) else saved)
        }
        val product = CustomProduct(UUID.randomUUID().toString(), name, code,
            com.mok.buylist.sync.MutationClock.next(), estimatedPriceKopecks = estimatedPriceKopecks,
            isWeighted = isWeighted)
        return db.withTransaction {
            dao.upsertCustomProduct(product)
            if (code.isNotEmpty()) dao.upsertCustomProductBarcode(CustomProductBarcode(product.id, code, product.updatedAt))
            addCustomToListInTransaction(product)
        }.also {
            if (it) refreshWidget()
        }
    }

    /** Find an active item by shared product identity, regardless of its source catalog. */
    @Volatile private var activeIdentityCache: Pair<List<Any>, Map<String, String>>? = null

    private suspend fun findActiveIdentity(key: String): ShoppingItem? {
        val active = dao.getItems()
        if (active.isEmpty()) return null
        active.firstOrNull { it.nameKey == key }?.let { return it }
        val links = dao.getStoreProducts()
        val products = dao.getLentaProducts().map { it.toProduct() }
        val custom = dao.getCustomProducts()
        val lentaCodes = dao.getProductBarcodes()
        val customCodes = dao.getCustomProductBarcodes()
        val redirects = currentCatalogRedirects()
        val shops = standardStoreDirectory(dao.getStores(), links)
        val inputs = listOf(products, custom, lentaCodes, customCodes, redirects, links, shops)
        val cached = activeIdentityCache
        val identities = if (cached?.first == inputs) cached.second else {
            receiptAwareCatalogIdentities(products, custom, lentaCodes, customCodes, redirects, links, shops)
                .also { activeIdentityCache = inputs to it }
        }
        val wanted = identities[key] ?: key
        return active.firstOrNull { item ->
            val itemKey = when {
                item.customProductId.isNotBlank() -> customKey(item.customProductId)
                item.productId > 0 -> "lenta:${item.productId}"
                else -> item.nameKey
            }
            (identities[itemKey] ?: itemKey) == wanted
        }
    }

    private suspend fun hasActiveIdentity(key: String): Boolean =
        findActiveIdentity(key) != null

    internal suspend fun containsActiveProduct(key: String): Boolean = hasActiveIdentity(key)

    suspend fun addCustomToList(product: CustomProduct, quantity: Int = 1, plannedStoreId: String? = null,
        selectedPriceKopecks: Long? = null, priceResolved: Boolean = false, refreshShoppingWidget: Boolean = true): Boolean {
        if (product.deleted) return false
        val added = db.withTransaction {
            addCustomToListInTransaction(product, quantity, plannedStoreId, selectedPriceKopecks, priceResolved)
        }
        if (added && refreshShoppingWidget) refreshWidget()
        return added
    }

    private suspend fun addCustomToListInTransaction(product: CustomProduct, quantity: Int = 1, plannedStoreId: String? = null,
        selectedPriceKopecks: Long? = null, priceResolved: Boolean = false): Boolean {
        if (!validPlannedStore(plannedStoreId)) return false
        archiveFinishedTrip()
        if (hasActiveIdentity(customKey(product.id))) return false
        val key = customKey(product.id)
        var existing = dao.findByKey(key)
        if (existing?.deleted == true) {
            archiveFinishedTrip(allowRemaining = true)
            existing = dao.findByKey(key)
        }
        val now = com.mok.buylist.sync.MutationClock.next()
        when {
            existing == null -> dao.insertItem(ShoppingItem(name = product.name, nameKey = key,
                customProductId = product.id, createdAt = now, authorId = profile.id,
                quantity = quantity.coerceIn(1, 999),
                weightGrams = if (product.isWeighted) 1000 else null,
                plannedStoreId = plannedStoreId.orEmpty(), plannedStoreAt = if (plannedStoreId != null) now else 0L))
            existing.deleted -> {
                dao.revive(existing.id, product.name, now, profile.id, quantity.coerceIn(1, 999))
                if (product.isWeighted) dao.setWeight(existing.id, 1000, now, profile.id)
                if (plannedStoreId != null) dao.setPlannedStore(existing.id, plannedStoreId, now)
            }
            else -> return false
        }
        val addedItem = dao.findByKey(key)
        if (addedItem != null) {
            val store = plannedStoreId?.takeIf { it.isNotBlank() }
                ?: if (priceResolved) null else defaultPurchaseStore(addedItem)?.takeIf { it.isNotBlank() }
                    ?.let { activePurchaseStore(it, now)?.id }
            val price = selectedPriceKopecks?.takeIf { it >= 0 }
                ?: if (priceResolved) null else store?.let { latestStorePrice(key, it) }
            if (price != null && store != null) dao.updateItem(addedItem.copy(
                plannedPriceKopecks = price, plannedPriceStoreId = store))
        }
        return true
    }

    private suspend fun validPlannedStore(storeId: String?): Boolean =
        storeId.isNullOrBlank() || ensureStoreAvailable(storeId)

    /** Import the previous device-local preference once, never overwrite a synchronized choice. */
    internal suspend fun importPlannedStores(previous: Map<String, String>) = db.withTransaction {
        for ((id, store) in previous) {
            val item = dao.findById(id) ?: continue
            if (!item.deleted && item.plannedStoreAt == 0L && validPlannedStore(store))
                dao.setPlannedStore(id, store, com.mok.buylist.sync.MutationClock.next())
        }
    }

    fun observeAllItems(): Flow<List<ShoppingItem>> = dao.observeAllItems()

    suspend fun getItems(): List<ShoppingItem> = dao.getItems()
    suspend fun actionItem(id: String): ShoppingItem? = dao.findById(id)
    suspend fun actionItemByKey(key: String): ShoppingItem? = dao.findByKey(key)

    /** Сколько товаров куплено в текущем списке — для полосы прогресса. */
    fun observeBoughtCount(): Flow<Int> = dao.observeBoughtCount()

    fun observeUsers(): Flow<List<AppUser>> = dao.observeUsers()

    /** Идентификатор текущего пользователя; пустая строка до регистрации. */
    val currentUserId: String get() = profile.id

    /**
     * Регистрация и смена имени. На первой регистрации привязываются локальные
     * товары без автора. Архивные покупки без подтверждённого автора не переписываются.
     */
    suspend fun saveProfile(rawName: String) {
        val name = normalizeName(rawName).take(MAX_NAME_LENGTH)
        if (name.isEmpty()) return
        val firstRegistration = profile.id.isEmpty()
        val saved = profile.save(name)
        db.withTransaction {
            dao.upsertUser(AppUser(saved.id, saved.name, com.mok.buylist.sync.MutationClock.next()))
            // Старые локальные товары привязываем только при ПЕРВОЙ регистрации.
            // При смене имени нельзя присваивать себе чужие записи без автора.
            if (firstRegistration) assignUnownedLocalItems(saved.id)
        }
    }

    private suspend fun assignUnownedLocalItems(me: String) {
        for (item in dao.getAllItems()) {
            val event = reassignPurchaseEvent(item.purchaseEvent, "", me)
            if (event != item.purchaseEvent) dao.updateItem(item.copy(purchaseEvent = event))
        }
        dao.claimItems(me)
        // Не назначаем автора архивным событиям с неизвестным покупателем:
        // импортированная запись без автора должна остаться неизвестной,
        // иначе вся история чужого телефона становится покупками владельца.

    }

    suspend fun addProduct(product: LentaProduct, quantity: Int = 1, plannedStoreId: String? = null,
        selectedPriceKopecks: Long? = null, refreshShoppingWidget: Boolean = true): Boolean =
        addProductInternal(product, quantity, plannedStoreId, refreshShoppingWidget, selectedPriceKopecks)

    private suspend fun addProductInternal(product: LentaProduct, quantity: Int, plannedStoreId: String?,
        refreshShoppingWidget: Boolean, selectedPriceKopecks: Long? = null): Boolean {
        if (product.id <= 0) return false
        val name = normalizeName(product.name)
        if (name.isEmpty()) return false
        val weightedUnit = dao.findLentaProduct(product.id)?.isWeighted ?: product.isWeighted
        val weighted = weightedUnit == true
        val key = "lenta:${product.id}"
        val now = com.mok.buylist.sync.MutationClock.next()
        val me = profile.id
        val added = db.withTransaction {
            if (!validPlannedStore(plannedStoreId)) return@withTransaction false
            // Все товары куплены: прошлый список уходит в архив, счётчик купленного обнуляется.
            archiveFinishedTrip()
            if (hasActiveIdentity(key)) return@withTransaction false
            var existing = dao.findByKey(key)
            if (existing?.deleted == true) {
                // Не теряем событие покупки при повторном добавлении до завершения похода.
                archiveFinishedTrip(allowRemaining = true)
                existing = dao.findByKey(key)
            }
            when {
                existing == null -> dao.insertItem(ShoppingItem(name = name, nameKey = key, productId = product.id, createdAt = now, authorId = me, quantity = if (weighted) 1 else quantity.coerceIn(1, 999), weightGrams = if (weighted) 1000 else null,
                    plannedStoreId = plannedStoreId.orEmpty(), plannedStoreAt = if (plannedStoreId != null) now else 0L))
                existing.deleted -> {
                    dao.revive(existing.id, name, now, me, if (weighted) 1 else quantity.coerceIn(1, 999))
                    dao.setWeight(existing.id, if (weighted) 1000 else null, now, me)
                    if (plannedStoreId != null) dao.setPlannedStore(existing.id, plannedStoreId, now)
                }
                else -> return@withTransaction false
            }
            val addedItem = dao.findByKey(key)
            if (addedItem != null) {
                val store = plannedStoreId?.takeIf { it.isNotBlank() } ?: lentaStoreId()
                val price = selectedPriceKopecks?.takeIf { it >= 0 } ?: if (store == lentaStoreId()) {
                    val saved = dao.findLentaProduct(product.id)?.toProduct()
                    latestLentaQuote(listOfNotNull(saved, product), selectedLentaAddress(), weightedUnit)?.priceKopecks
                } else latestStorePrice(key, store)
                if (price != null) dao.updateItem(addedItem.copy(
                    plannedPriceKopecks = price, plannedPriceStoreId = store))
            }
            true
        }
        if (added && refreshShoppingWidget) refreshWidget()
        return added
    }

    suspend fun buyScannedCustom(product: CustomProduct, priceOverride: Long? = null,
        storeName: String = "", weightGrams: Int? = null): ScannedPurchaseResult? {
        if (product.isWeighted && (weightGrams == null || weightGrams !in 1..999000)) return null
        if (product.deleted) return null
        val normalizedStore = normalizeName(storeName).take(100)
        val result = db.withTransaction {
            val now = com.mok.buylist.sync.MutationClock.next()
            val storeId = if (normalizedStore.isBlank()) "" else {
                activePurchaseStore(normalizedStore, now)?.id ?: return@withTransaction null
            }
            attachBoughtProductToStore(storeId, customKey(product.id), now)
            val planned = findActiveIdentity(customKey(product.id))
            if (planned != null) {
                val weighed = if (product.isWeighted) planned.copy(weightGrams = weightGrams) else planned
                dao.updateItem(weighed.copy(deleted = true, updatedAt = now, authorId = profile.id,
                    purchaseEvent = purchaseEvent(weighed, null, now, profile.id, priceOverride,
                        storeId = storeId)))
                return@withTransaction ScannedPurchaseResult(weighed, false)
            }
            val base = ShoppingItem(name = product.name, customProductId = product.id,
                createdAt = now, updatedAt = now, authorId = profile.id, deleted = true,
                weightGrams = weightGrams)
            val event = purchaseEvent(base, null, now, profile.id, priceOverride,
                impulsive = true, storeId = storeId)
            val eventId = checkNotNull(decodePurchaseEvent(event)).id
            val bought = base.copy(nameKey = "impulse:$eventId", purchaseEvent = event)
                .also { dao.insertItem(it) }
            ScannedPurchaseResult(bought, true)
        }
        refreshWidget()
        return result
    }

    private suspend fun ensureLentaStore(now: Long) {
        if (dao.getStores().none { it.id == lentaStoreId() && !it.deleted })
            dao.upsertStore(ShoppingStore(lentaStoreId(), "Лента", updatedAt = now))
    }

    suspend fun buyScanned(product: LentaProduct, priceOverride: Long? = null, weightGrams: Int? = null,
        storeName: String? = null): ScannedPurchaseResult? {
        if (weightGrams != null && weightGrams !in 1..999000) return null
        if ((dao.findLentaProduct(product.id)?.isWeighted ?: product.isWeighted) == true && weightGrams == null) return null
        val name = normalizeName(product.name)
        if (product.id <= 0 || name.isEmpty()) return null
        val item = db.withTransaction {
            val now = com.mok.buylist.sync.MutationClock.next()
            val store = activePurchaseStore(storeName ?: "Лента", now) ?: return@withTransaction null
            val storeId = store.id
            val address = selectedLentaAddress()
            val current = dao.getLentaProducts().firstOrNull { it.id == product.id }?.toProduct()?.takeIf {
                address.isNotBlank() && it.address == address && it.channel == "locc"
            }
            // UI supplies the selected store's price, including an explicit unknown price.
            val effectivePrice = priceOverride ?: latestStorePrice("lenta:${product.id}", storeId)
            val offer = current.takeIf { storeId == lentaStoreId() && (storeName == null || effectivePrice != null) }
            attachBoughtProductToStore(storeId, "lenta:${product.id}", now)
            val planned = findActiveIdentity("lenta:${product.id}")
            if (planned != null) {
                val weighed = if (weightGrams != null) planned.copy(weightGrams = weightGrams, quantity = 1) else planned
                dao.updateItem(weighed.copy(deleted = true, updatedAt = now, authorId = profile.id,
                    purchaseEvent = purchaseEvent(weighed, offer, now, profile.id, effectivePrice,
                        storeId = storeId)))
                return@withTransaction ScannedPurchaseResult(planned, impulsive = false)
            }
            val base = ShoppingItem(name = name, productId = product.id, createdAt = now, updatedAt = now,
                authorId = profile.id, deleted = true, weightGrams = weightGrams)
            val event = purchaseEvent(base, offer, now, profile.id, effectivePrice,
                impulsive = true, storeId = storeId)
            val eventId = checkNotNull(decodePurchaseEvent(event)).id
            val bought = base.copy(nameKey = "impulse:$eventId", purchaseEvent = event).also { dao.insertItem(it) }
            ScannedPurchaseResult(bought, impulsive = true)
        }
        refreshWidget()
        return item
    }

    /** The widget has no store picker. Resolve a saved choice or the only known active store. */
    private suspend fun defaultPurchaseStore(item: ShoppingItem): String? {
        val stores = dao.getStores().filterNot { it.deleted }
        fun name(id: String) = if (id == lentaStoreId()) "Лента" else stores.firstOrNull { it.id == id }?.name
        val redirects = currentCatalogRedirects()
        fun canonicalStore(id: String) = redirects["store:$id"]?.removePrefix("store:") ?: id
        if (item.plannedStoreId.isNotBlank()) {
            name(canonicalStore(item.plannedStoreId))?.let { return it }
        }
        val key = when {
            item.customProductId.isNotBlank() -> customKey(item.customProductId)
            item.productId > 0 -> "lenta:${item.productId}"
            else -> return ""
        }
        val aliases = sharedCatalogIdentities(dao.getLentaProducts().map { it.toProduct() }, dao.getCustomProducts(),
            dao.getProductBarcodes(), dao.getCustomProductBarcodes(), redirects)
        val canonical = aliases[key] ?: key
        val ids = mutableSetOf<String>()
        if (canonical.startsWith("lenta:")) ids += lentaStoreId()
        dao.getStoreProducts().filter { !it.deleted && (aliases[it.productKey] ?: it.productKey) == canonical }
            .forEach { ids += canonicalStore(it.storeId) }
        val events = dao.getBought().mapNotNull { decodePurchaseEvent(it.purchaseEvent) } +
            dao.getArchives().flatMap { archive -> archive.events.mapNotNull(::decodePurchaseEvent) }
        events.forEach { event ->
            val eventKey = if (event.customProductId.isNotBlank()) customKey(event.customProductId)
                else event.productId?.let { "lenta:$it" }.orEmpty()
            if ((aliases[eventKey] ?: eventKey) == canonical && event.storeId.isNotBlank()) ids += canonicalStore(event.storeId)
        }
        val known = ids.mapNotNull(::name).distinct()
        return when (known.size) { 0 -> ""; 1 -> known.single(); else -> null }
    }

    /** Товар куплен — убираем из списка (в историю он уже записан при добавлении). */
    suspend fun buy(id: String, priceOverride: Long? = null, impulsive: Boolean = false,
        storeName: String? = null, weightGrams: Int? = null): Boolean {
        if (weightGrams != null) require(weightGrams in 1..999000)
        val changed = db.withTransaction {
            val item = dao.findById(id) ?: return@withTransaction false
            if (item.deleted) return@withTransaction false
            val now = com.mok.buylist.sync.MutationClock.next()
            val address = selectedLentaAddress()
            val product = dao.getLentaProducts().firstOrNull { it.id == item.productId }?.toProduct()?.takeIf {
                address.isNotBlank() && it.address == address && it.channel == "locc"
            }
            val chosenStore = storeName ?: defaultPurchaseStore(item) ?: return@withTransaction false
            val normalizedStore = normalizeName(chosenStore).take(100)
            if (item.productId > 0 && normalizedStore.isEmpty()) return@withTransaction false
            val storeId = if (normalizedStore.isEmpty()) "" else {
                activePurchaseStore(normalizedStore, now)?.id ?: return@withTransaction false
            }
            val productKey = when {
                item.customProductId.isNotBlank() -> customKey(item.customProductId)
                item.productId > 0 -> "lenta:${item.productId}"
                else -> ""
            }
            val effectivePrice = priceOverride ?: latestStorePrice(productKey, storeId)
                ?: item.plannedPriceKopecks?.takeIf { item.plannedPriceStoreId == storeId }
            val offer = product.takeIf { storeId == lentaStoreId() && (storeName == null || effectivePrice != null) }
            attachBoughtProductToStore(storeId, productKey, now)
            val boughtItem = if (weightGrams != null) item.copy(weightGrams = weightGrams, quantity = 1) else item
            if ((dao.findLentaProduct(item.productId)?.isWeighted == true || product?.isWeighted == true) && boughtItem.weightGrams == null) return@withTransaction false
            dao.updateItem(boughtItem.copy(deleted = true, updatedAt = now, authorId = profile.id,
                purchaseEvent = purchaseEvent(boughtItem, offer,
                    now, profile.id, effectivePrice, impulsive, storeId)))
            true
        }
        if (changed) refreshWidget()
        return changed
    }

    /**
     * Correct an existing purchase in-place without changing event ID or boughtAt.
     * The revision timestamp makes the corrected version win when QR snapshots merge.
     */
    suspend fun amendPurchase(eventId: String, unitPrice: Long?, storeName: String,
        quantity: Int? = null, weightGrams: Int? = null): String? {
        if (unitPrice != null && unitPrice < 0) return "Неверная цена"
        if (quantity != null && quantity !in 1..999) return "Неверное количество"
        if (weightGrams != null && weightGrams !in 1..999000) return "Неверный вес"
        val normalizedStore = normalizeName(storeName).take(100)
        return db.withTransaction {
            val bought = dao.getBought().firstOrNull {
                decodePurchaseEvent(it.purchaseEvent)?.id == eventId
            }
            val archive = if (bought == null) dao.getArchives().firstOrNull { list ->
                list.events.any { decodePurchaseEvent(it)?.id == eventId }
            } else null
            if (bought == null && archive == null) return@withTransaction "Покупка не найдена"
            val now = com.mok.buylist.sync.MutationClock.next()
            val storeId = if (normalizedStore.isEmpty()) "" else {
                activePurchaseStore(normalizedStore, now)?.id ?: return@withTransaction "Магазин не найден"
            }
            if (bought != null) {
                val amended = amendPurchaseEvent(bought.purchaseEvent, unitPrice, storeId, now, quantity, weightGrams)
                    ?: return@withTransaction "Не удалось изменить покупку"
                val corrected = checkNotNull(decodePurchaseEvent(amended))
                dao.updateItem(bought.copy(purchaseEvent = amended, updatedAt = now,
                    quantity = corrected.quantity, weightGrams = corrected.weightGrams))
                decodePurchaseEvent(amended)?.let { event ->
                    attachBoughtProductToStore(storeId, when {
                        event.customProductId.isNotBlank() -> customKey(event.customProductId)
                        event.productId != null -> "lenta:${event.productId}"
                        else -> ""
                    }, now)
                }
                return@withTransaction null
            }
            if (archive == null) return@withTransaction "Покупка не найдена"
            val index = archive.events.indexOfFirst { decodePurchaseEvent(it)?.id == eventId }
            if (index < 0) return@withTransaction "Покупка не найдена"
            val amended = amendPurchaseEvent(archive.events[index], unitPrice, storeId, now, quantity, weightGrams)
                ?: return@withTransaction "Не удалось изменить покупку"
            val corrected = checkNotNull(decodePurchaseEvent(amended))
            val updatedEvents = archive.events.toMutableList().apply { set(index, amended) }
            val updatedCounts = archive.counts.toMutableList().apply { set(index, corrected.quantity) }
            dao.updateArchived(archive.copy(purchaseEvents = updatedEvents.joinToString("\n"),
                quantities = updatedCounts.joinToString("\n")))
            updatedEvents.firstNotNullOfOrNull { encoded ->
                decodePurchaseEvent(encoded)?.takeIf { it.id == eventId }
            }?.let { event ->
                attachBoughtProductToStore(storeId, when {
                    event.customProductId.isNotBlank() -> customKey(event.customProductId)
                    event.productId != null -> "lenta:${event.productId}"
                    else -> ""
                }, now)
            }
            refreshArchitectureProjection()
            null
        }
    }

    suspend fun setQuantity(id: String, quantity: Int) {
        db.withTransaction {
            val item = dao.findById(id) ?: return@withTransaction
            com.mok.buylist.sync.MutationClock.observe(item.updatedAt)
            dao.setQuantity(id, quantity.coerceIn(1, 999), com.mok.buylist.sync.MutationClock.next(), profile.id)
        }
        refreshWidget()
    }

    suspend fun setWeight(id: String, grams: Int?) {
        require(grams == null || grams in 1..999000)
        db.withTransaction {
            val item = dao.findById(id) ?: return@withTransaction
            if (grams == null && item.productId > 0 && dao.findLentaProduct(item.productId)?.isWeighted == true) return@withTransaction
            com.mok.buylist.sync.MutationClock.observe(item.updatedAt)
            dao.setWeight(id, grams, com.mok.buylist.sync.MutationClock.next(), profile.id)
        }
        refreshWidget()
    }

    /** Replace a planned card atomically. A purchased card is never reused or modified. */
    internal suspend fun replacePlannedProduct(original: ShoppingItem, targetKey: String): String? {
        val issue = db.withTransaction {
            val current = dao.findById(original.id)
            if (current == null || current.deleted || current != original)
                return@withTransaction "Позиция изменилась. Откройте её снова."
            if (targetKey == current.nameKey || hasActiveIdentity(targetKey))
                return@withTransaction "Этот вариант уже в списке"
            if (dao.findByKey(targetKey) != null)
                return@withTransaction "Этот вариант уже куплен в текущем походе"
            val custom = if (targetKey.startsWith("custom:"))
                dao.getCustomProducts().firstOrNull { customKey(it.id) == targetKey && !it.deleted } else null
            val lenta = targetKey.removePrefix("lenta:").toLongOrNull()?.takeIf { targetKey.startsWith("lenta:") }
                ?.let { dao.findLentaProduct(it) }
            val name = custom?.name ?: lenta?.name ?: return@withTransaction "Вариант больше недоступен"
            val weighted = custom?.isWeighted ?: (lenta?.isWeighted == true)
            val store = current.plannedStoreId.takeIf { validPlannedStore(it) }.orEmpty()
            com.mok.buylist.sync.MutationClock.observe(current.updatedAt)
            val at = com.mok.buylist.sync.MutationClock.next()
            val replacement = plannedReplacement(current, targetKey, name, weighted, store, at, profile.id)
            dao.deleteById(current.id)
            dao.upsertTombstone(tomb(TombKind.ITEM, current.nameKey, at))
            dao.insertItem(replacement)
            null
        }
        if (issue == null) refreshWidget()
        return issue
    }

    /** Удаление из списка без покупки: строка стирается, в историю подсказок товар остаётся. */
    suspend fun remove(id: String): Pair<ShoppingItem, Long>? {
        val removed = db.withTransaction {
            val item = dao.findById(id)?.takeUnless { it.deleted } ?: return@withTransaction null
            val at = maxOf(com.mok.buylist.sync.MutationClock.next(), item.updatedAt + 1)
            dao.deleteById(id)
            dao.upsertTombstone(tomb(TombKind.ITEM, item.nameKey, at))
            item to at
        }
        if (removed != null) refreshWidget()
        return removed
    }

    suspend fun clearList(): Int {
        val removed = db.withTransaction {
            val items = dao.getItems()
            val bought = dao.getBought()
            if (items.isEmpty() && bought.isEmpty()) return@withTransaction 0
            val at = maxOf(com.mok.buylist.sync.MutationClock.next(),
                (items.maxOfOrNull { it.updatedAt } ?: 0L) + 1)
            dao.upsertTombstones(items.map { tomb(TombKind.ITEM, it.nameKey, at) })
            items.forEach { dao.deleteById(it.id) }
            archiveFinishedTrip()
            items.size + bought.size
        }
        if (removed > 0) refreshWidget()
        return removed
    }

    fun observeUndoTombstones() = dao.observeTombstones()
    fun observeCatalogRedirects() = dao.observeTombstones().map { rows ->
        catalogRedirects(rows.mapNotNull { row -> TombKind.fromCode(row.kind)?.let { SyncTomb(it, row.target, row.deletedAt) } })
    }
    private suspend fun currentCatalogRedirects() = catalogRedirects(dao.getTombstones().mapNotNull { row ->
        TombKind.fromCode(row.kind)?.let { SyncTomb(it, row.target, row.deletedAt) }
    })

    /** Read-only eligibility check; the same guard is used within the undo transaction. */
    suspend fun canUndoListAction(before: ShoppingItem?, after: ShoppingItem?, removedAt: Long?): Boolean =
        db.withTransaction { matchesUndoRevision(before, after, removedAt) }

    private suspend fun matchesUndoRevision(before: ShoppingItem?, after: ShoppingItem?, removedAt: Long?): Boolean {
        val snapshot = before ?: after ?: return false
        val current = dao.findById(snapshot.id)
        val marker = dao.getTombstones().firstOrNull { it.kind == TombKind.ITEM.code && it.target == snapshot.nameKey }
        if (after != null) {
            if (current != after || (marker != null && marker.deletedAt >= after.updatedAt)) return false
        } else if (before == null || current != null || removedAt == null || marker?.deletedAt != removedAt) return false
        if (before != null) {
            val existing = dao.findByKey(before.nameKey)
            if (existing != null && existing.id != before.id) return false
            if (current == null && hasActiveIdentity(before.nameKey)) return false
        }
        return true
    }

    /** Exact revision guard prevents undo from changing a newer or archived purchase. */
    suspend fun undoListAction(before: ShoppingItem?, after: ShoppingItem?, removedAt: Long?): Boolean {
        val snapshot = before ?: after ?: return false
        val changed = db.withTransaction {
            if (!matchesUndoRevision(before, after, removedAt)) return@withTransaction false
            val current = dao.findById(snapshot.id)
            val marker = dao.getTombstones().firstOrNull { it.kind == TombKind.ITEM.code && it.target == snapshot.nameKey }
            val now = maxOf(com.mok.buylist.sync.MutationClock.next(), snapshot.updatedAt + 1,
                (after?.updatedAt ?: 0L) + 1, (marker?.deletedAt ?: 0L) + 1)
            if (before == null) {
                dao.deleteById(snapshot.id)
                dao.upsertTombstone(tomb(TombKind.ITEM, snapshot.nameKey, now))
            } else {
                val restored = before.copy(updatedAt = now, authorId = profile.id)
                if (current == null) dao.insertItem(restored) else dao.updateItem(restored)
            }
            true
        }
        if (changed) refreshWidget()
        return changed
    }

    /** Отмена покупки или удаления: товар возвращается на прежнее место. */
    suspend fun restore(item: ShoppingItem) {
        val now = com.mok.buylist.sync.MutationClock.next()
        val me = profile.id
        db.withTransaction {
            if (decodePurchaseEvent(item.purchaseEvent)?.impulsive == true) {
                dao.deleteById(item.id)
                dao.upsertTombstone(tomb(TombKind.ITEM, item.nameKey, now))
                return@withTransaction
            }
            // Строка могла исчезнуть, если после покупки начался новый список, — тогда вставляем заново.
            if (dao.markRestored(item.id, now, me) == 0 && dao.findByKey(item.nameKey) == null) {
                dao.insertItem(item.copy(deleted = false, updatedAt = now, authorId = me, purchaseEvent = ""))
            }
        }
        refreshWidget()
    }

    /**
     * Если в списке не осталось непокупленного, а купленное есть, — переносит его в архив с датой
     * и обнуляет прогресс. Ничего не делает, пока в списке есть что покупать.
     */
    suspend fun finishTripIfDone() {
        db.withTransaction { archiveFinishedTrip() }
    }

    /** Завершает поход с купленными товарами; непокупленные остаются в следующем списке. */
    suspend fun finishTrip() {
        val finished = db.withTransaction { archiveFinishedTrip(allowRemaining = true) }
        if (finished) refreshWidget()
    }

    private val receiptAttachments by lazy {
        ReceiptAttachments(context, (storageNamespace ?: db.openHelper.databaseName ?: "local") + ":" + profile.id)
    }

    private suspend fun migrateLegacyReceipts() {
        val known = dao.getReceipts().mapTo(HashSet()) { it.key }
        for (archive in dao.getArchives()) {
            val receipt = runCatching { receiptAttachments.read(archive.uid) }.getOrNull() ?: continue
            if (!known.add(receipt.key)) continue
            val names = archive.events.mapNotNull(::decodePurchaseEvent).map { it.storeId }.filter { it.isNotBlank() }.distinct()
            val store = if (receipt.seller.contains("лента", true)) lentaStoreId()
                else names.singleOrNull() ?: ""
            val at = com.mok.buylist.sync.MutationClock.next()
            dao.upsertReceipts(listOf(StoredReceipt(receipt.key, archive.uid, store, receipt.sanitizedJson(), at)))
            val links = receiptAttachments.links(archive.uid, receipt).map { (index, ids) ->
                StoredReceiptLink(receipt.key, index, ids, at)
            }
            dao.upsertReceiptLinks(links)
        }
    }
    /** Preserve old link versions in the existing append-only history triggers. */
    private suspend fun retireDeletedReceiptReservations() {
        val receipts = dao.getReceipts()
        val links = dao.getReceiptLinks()
        val tombs = dao.getTombstones().filter { it.kind == TombKind.ARCHIVE.code }
        val archives = dao.getArchives().mapTo(HashSet()) { it.uid }
        val deletedArchives = tombs.filterNot { it.target.startsWith("purchase:") }.associate { it.target to it.deletedAt }
        val deletedEvents = tombs.filter { it.target.startsWith("purchase:") }.associate { it.target.removePrefix("purchase:") to it.deletedAt }
        val updated = retireDeletedReceiptLinks(receipts, links, archives, deletedArchives, deletedEvents)
        val changed = updated.zip(links).filter { (new, old) -> new != old }.map { it.first }
        if (changed.isNotEmpty()) {
            changed.forEach { com.mok.buylist.sync.MutationClock.observe(it.updatedAt) }
            dao.upsertReceiptLinks(changed)
        }
    }

    internal suspend fun prepareReceipts() = db.withTransaction {
        migrateLegacyReceipts()
        retireDeletedReceiptReservations()
    }
    internal fun observeReceipts() = dao.observeReceipts()
    internal fun observeReceiptLinks() = dao.observeReceiptLinks()

    internal suspend fun attachReceipt(uid: String, receipt: ReceiptDocument, storeName: String): String? = db.withTransaction {
        migrateLegacyReceipts()
        if (dao.archiveIdByUid(uid) == null) return@withTransaction "Поход не найден"
        val old = dao.getReceipts().firstOrNull { it.key == receipt.key }
        if (old != null && !old.matchesDocument(receipt)) return@withTransaction "Фискальные данные чека изменились"
        if (old != null && !old.deleted && old.archiveUid != uid && dao.archiveIdByUid(old.archiveUid) != null)
            return@withTransaction "Чек уже прикреплён к другому походу"
        if (old != null && old.archiveUid != uid && dao.getArchives().any { it.uid == old.archiveUid && it.events.any { event -> decodePurchaseEvent(event)?.id in receiptEventIds(receipt) } })
            return@withTransaction "Сначала перенесите покупки из прежнего похода"
        val store = activePurchaseStore(normalizeName(storeName).take(100), com.mok.buylist.sync.MutationClock.next())
            ?: return@withTransaction "Выберите действующий магазин"
        val at = com.mok.buylist.sync.MutationClock.next()
        if (old != null && (old.storeId != store.id || old.archiveUid != uid)) {
            dao.upsertReceiptLinks(dao.getReceiptLinks().filter { it.receiptKey == receipt.key }.map { it.copy(eventIds = "", updatedAt = at) })
        }
        dao.upsertReceipts(listOf(StoredReceipt(receipt.key, uid, store.id, old?.json ?: receipt.sanitizedJson(), at)))
        refreshArchitectureProjection()
        null
    }

    private suspend fun receiptStore(raw: String): ShoppingStore {
        val name = normalizeName(raw)
        require(name.isNotBlank() && name.length <= 100) { "Укажите название магазина" }
        return createStore(name) ?: error("Не удалось сохранить магазин")
    }

    /** Read pending candidates from one consistent snapshot, independently of UI flow subscriptions. */
    internal suspend fun pendingReceiptNormalization(): List<Pair<CustomProduct, String>> = db.withTransaction {
        val products = dao.getCustomProducts()
        val links = dao.getStoreProducts()
        val stores = standardStoreDirectory(dao.getStores(), links)
        val codes = dao.getCustomProductBarcodes()
        val redirects = currentCatalogRedirects()
        val identities = receiptAwareCatalogIdentities(dao.getLentaProducts().map { it.toProduct() },
            products, dao.getProductBarcodes(), codes, redirects, links, stores)
        products.mapNotNull { product ->
            val key = customKey(product.id)
            if (key in redirects || key in redirects.values || identities[key] != key) null
            else receiptProviderChain(product, links, stores, codes)?.let { product to it }
        }.sortedBy { it.first.id }
    }

    internal suspend fun receiptProviderChainForProduct(expected: CustomProduct): String? = db.withTransaction {
        val product = dao.getCustomProducts().singleOrNull { it.id == expected.id && !it.deleted }
            ?: return@withTransaction null
        val redirects = currentCatalogRedirects()
        if (product != expected || customKey(product.id) in redirects || customKey(product.id) in redirects.values)
            return@withTransaction null
        val links = dao.getStoreProducts()
        receiptProviderChain(product, links, standardStoreDirectory(dao.getStores(), links), dao.getCustomProductBarcodes())
    }

    /** Read one immutable catalog projection for all lines of a receipt. */
    internal suspend fun receiptCatalogOptions(storeName: String, address: String): List<ReceiptCatalogOption> =
        db.withTransaction {
            val stores = dao.getStores()
            val name = normalizeName(storeName)
            val storeIds = if (nameKeyOf(name) == nameKeyOf("Лента")) setOf(lentaStoreId())
                else stores.filter { !it.deleted && it.nameKey == nameKeyOf(name) }.mapTo(hashSetOf()) { it.id } + stableStoreId(name)
            refreshArchitectureProjection()
            val verified = dao.getCatalogReferences().filter { it.ownerType == "card" && it.status == "mapped" }
                .associate { it.legacyKey to it.productUuid }
            receiptCatalogOptionsForStores(storeIds, address).map { option ->
                option.copy(productUuid = verified[option.key])
            }
        }

    private suspend fun receiptCatalogOptionsForStores(storeIds: Set<String>, address: String): List<ReceiptCatalogOption> {
        val own = dao.getCustomProducts().filterNot { it.deleted }
        val lenta = dao.getLentaProducts().map { it.toProduct() }
        val ownCodes = dao.getCustomProductBarcodes()
        val lentaCodes = dao.getProductBarcodes()
        val redirects = currentCatalogRedirects()
        val identities = sharedCatalogIdentities(lenta, own, lentaCodes, ownCodes, redirects)
        val barcodeIndex = CatalogBarcodeIndex(own, lenta, ownCodes, lentaCodes)
        val links = dao.getStoreProducts().filter { it.storeId in storeIds && !it.deleted }
            .groupBy { identities[it.productKey] ?: it.productKey }
        val magnitSelected = dao.getStores().any { it.id in storeIds && !it.deleted && it.nameKey == nameKeyOf(MAGNIT_STORE_NAME) }
        val outlet = selectedMagnitOutlet()
        val live = if (magnitSelected) latestOutletObservations(dao.getOutletPrices("magnit", outlet), "magnit", outlet)
            .groupBy { identities[it.productKey] ?: it.productKey } else emptyMap()
        fun price(key: String, weighted: Boolean?): Long? {
            val membership = links[identities[key] ?: key].orEmpty()
            val quote = latestCompatibleOutletQuote(live[identities[key] ?: key].orEmpty(),
                "magnit", outlet, weighted).takeIf { membership.isNotEmpty() }
            val saved = savedStoreQuote(membership.filter { it.priceKopecks != null }
                .maxWithOrNull(compareBy<StoreProduct> { it.updatedAt }.thenBy { it.productKey }))
            return chooseStoreQuote(magnitSelected, saved, quote, null)?.priceKopecks
        }
        fun linked(key: String) = (identities[key] ?: key) in links
        val rows = own.map { product ->
            val key = customKey(product.id)
            val codes = barcodeIndex.codes(key)
            ReceiptCatalogOption(key, product.name, product.isWeighted, price(key, product.isWeighted), codes,
                storeLinked = linked(key), official = magnitSelected && magnitArticleForProduct(key, redirects) != null)
        } + lenta.map { product ->
            val key = "lenta:" + product.id
            val codes = barcodeIndex.codes(key)
            val offer = lentaStoreQuote(product, address, product.isWeighted)?.priceKopecks
                .takeIf { lentaStoreId() in storeIds }
            ReceiptCatalogOption(key, product.name, product.isWeighted, price(key, product.isWeighted) ?: offer, codes,
                storeLinked = lentaStoreId() in storeIds || linked(key),
                official = lentaStoreId() in storeIds || (magnitSelected && magnitArticleForProduct(key, redirects) != null), pack = product.pack)
        }
        return rows.groupBy { identities[it.key] ?: it.key }.map { (key, related) ->
            val primary = related.firstOrNull { it.key == key } ?: related.first()
            primary.copy(key = key, codes = related.flatMap { it.codes }.toSet(),
                storeLinked = related.any { it.storeLinked }, official = related.any { it.official })
        }
    }

    private suspend fun archiveCatalogProduct(rawName: String, rawCode: String, weighted: Boolean, storeId: String,
        seed: String, price: Long? = null, selectedKey: String? = null): Pair<Long?, String> {
        val name = normalizeName(rawName)
        val code = rawCode.trim()
        require(name.isNotBlank() && name.length <= MAX_CUSTOM_PRODUCT_NAME_LENGTH) { "Проверьте название товара" }
        require(code.isBlank() || validProductBarcode(code)) { "Некорректный штрихкод" }
        val options = receiptCatalogOptionsForStores(setOf(storeId), selectedLentaAddress())
        val line = ReceiptLine(name, if (weighted) 11 else 0, java.math.BigDecimal.ONE, price ?: -1, price ?: -1, code)
        val match = CatalogResolver(options).resolveLocal(line)
        val chosen = when {
            selectedKey == RECEIPT_NEW_PRODUCT -> null
            selectedKey?.startsWith("uuid:") == true -> {
                val uuid = selectedKey.removePrefix("uuid:")
                val mapping = dao.findCatalogIdentityByUuid(uuid) ?: error("UUID товара больше недоступен")
                // Recheck the live snapshot in the same import transaction.
                // A competing mapping or invalid redirect must not resolve by guess.
                val inventory = catalogUuidInventory(buildSnapshot(importLegacyReceipts = false), dao.getAllOutletPrices())
                require(inventory.ids[mapping.legacyKey]?.toString() == uuid) { "Идентификатор товара изменился" }
                require(mapping.legacyKey !in inventory.missingCards) { "Товар больше недоступен" }
                mapping.legacyKey
            }
            else -> selectedKey ?: match.suggested
        }
        if (chosen != null) {
            val redirects = currentCatalogRedirects()
            val key = redirects[chosen] ?: chosen
            val row = options.firstOrNull { it.key == key || it.key == chosen }
                ?: error("Выбранный товар больше недоступен: $name")
            require(row.weighted == weighted) { "Единица продажи товара изменилась: $name" }
            return if (row.key.startsWith("lenta:")) row.key.removePrefix("lenta:").toLong() to ""
                else null to row.key.removePrefix("custom:")
        }
        // Even an explicit new-card choice cannot duplicate a unique known
        // barcode or an already identified item of this store.
        if (selectedKey == RECEIPT_NEW_PRODUCT && match.suggested != null) {
            val key = match.suggested
            return if (key.startsWith("lenta:")) key.removePrefix("lenta:").toLong() to ""
                else null to key.removePrefix("custom:")
        }
        require(match.allowCreate && match.options.isEmpty()) { "Выберите существующий товар для позиции: $name" }
        require(code.isBlank() || options.none { row -> row.codes.any { com.mok.buylist.sync.barcodeMatches(it, code) } }) {
            "Штрихкод уже принадлежит товару: $name"
        }
        // A deterministic store-scoped key prevents creating the same unnamed
        // receipt item on every import. Keep the receipt's spelling separately.
        val normalized = receiptCatalogName(name, weighted)
        val id = UUID.nameUUIDFromBytes(("store-item:v1:" + storeId + ":" + weighted + ":" +
            normalized + ":" + code).toByteArray(Charsets.UTF_8)).toString()
        val own = dao.getCustomProducts()
        val redirects = currentCatalogRedirects()
        val target = redirects[customKey(id)]
        if (target != null) {
            val existing = options.firstOrNull { it.key == target } ?: error("Товар был объединён. Обновите каталог.")
            require(existing.weighted == weighted) { "Единица продажи товара изменилась" }
            return if (target.startsWith("lenta:")) target.removePrefix("lenta:").toLong() to ""
                else null to target.removePrefix("custom:")
        }
        val existing = own.firstOrNull { it.id == id }
        if (existing != null && !existing.deleted) return null to id
        val now = com.mok.buylist.sync.MutationClock.next()
        dao.upsertCustomProduct(CustomProduct(id = id, name = name, barcode = code,
            updatedAt = maxOf(now, (existing?.updatedAt ?: 0L) + 1), isWeighted = weighted))
        if (code.isNotBlank()) dao.upsertCustomProductBarcode(CustomProductBarcode(id, code, now))
        return null to id
    }

    /** The fiscal spelling remains in StoredReceipt; purchases use the selected card. */
    private suspend fun receiptPurchaseCatalogName(productId: Long?, customId: String, fallback: String): String {
        val title = if (productId != null) dao.findLentaProduct(productId)?.name
            else dao.getCustomProducts().firstOrNull { it.id == customId && !it.deleted }?.name
        return normalizeName(title.orEmpty()).ifBlank { normalizeName(fallback) }
    }

    internal suspend fun createArchiveFromReceipt(
        receipt: ReceiptDocument,
        rawStore: String,
        units: Map<Int, Int>,
        selections: Map<Int, String> = emptyMap(),
        persistSelectedProducts: suspend () -> Map<Int, String> = { selections },
    ): ReceiptArchiveResult {
        val uid = receiptArchiveUid(receipt)
        val lines = resolvedReceiptImportLines(receipt, units)
        val completed = receiptDateMillis(receipt.date) ?: error("Не удалось определить дату и время чека")
        return db.withTransaction {
            migrateLegacyReceipts()
            val existing = dao.getReceipts().firstOrNull { it.key == receipt.key && !it.deleted }
            if (existing != null) {
                require(existing.matchesDocument(receipt)) { "Фискальные данные чека изменились" }
                require(dao.archiveIdByUid(existing.archiveUid) != null) { "Чек сохранён отдельно от удалённого похода" }
                return@withTransaction ReceiptArchiveResult(existing.archiveUid)
            }
            require(dao.getTombstones().none { it.kind == TombKind.ARCHIVE.code && it.target == uid }) { "Архив этого чека был удалён" }
            val archives = dao.getArchives()
            require(archives.none { it.uid == uid }) { "Архив этого чека уже существует" }
            val ids = lines.indices.map { receiptEntryId(receipt, it) }.toSet()
            require(archives.none { a -> a.events.any { decodePurchaseEvent(it)?.id in ids } }) { "Позиции чека уже есть в архиве" }
            require(dao.getTombstones().none { it.kind == TombKind.ARCHIVE.code && ids.any { id -> it.target == com.mok.buylist.sync.archivePurchaseDeletionKey(id) } }) { "Позиции этого чека уже удалялись из архива" }
            // The caller supplies only prepared database writes. Nested Room transactions
            // use the same transaction context, so a failed import rolls back the catalog too.
            val resolvedSelections = persistSelectedProducts()
            val store = receiptStore(rawStore)
            val now = com.mok.buylist.sync.MutationClock.next()
            val events = lines.mapIndexed { index, line ->
                val (productId, ownId) = archiveCatalogProduct(line.name.take(MAX_CUSTOM_PRODUCT_NAME_LENGTH), line.barcode, line.weighted, store.id,
                    "receipt-product:" + receipt.key + ":" + index, line.price, resolvedSelections[index])
                val key = productId?.let { "lenta:$it" } ?: customKey(ownId)
                attachBoughtProductToStore(store.id, key, now)
                val catalogName = receiptPurchaseCatalogName(productId, ownId, line.name)
                PurchaseEvent(receiptEntryId(receipt, index), productId, catalogName, line.price, "receipt",
                    line.quantity ?: 1, completed, profile.id, "", "", 0, weightGrams = line.grams,
                    customProductId = ownId, storeId = store.id, revisedAt = now)
            }
            val archive = ArchivedList(uid = uid, completedAt = completed, itemCount = events.size,
                items = events.joinToString("\n") { it.name }, buyers = events.joinToString("\n") { it.buyer },
                quantities = events.joinToString("\n") { it.quantity.toString() }, purchaseEvents = events.joinToString("\n", transform = ::encodePurchaseEvent))
            check(archivedPurchaseTotal(archive).kopecks == receipt.total) { "Итог архива не совпадает с чеком" }
            dao.insertArchived(archive)
            dao.upsertReceipts(listOf(StoredReceipt(receipt.key, uid, store.id, receipt.sanitizedJson(), now)))
            dao.upsertReceiptLinks(events.mapIndexed { index, event -> StoredReceiptLink(receipt.key, index, event.id, now) })
            refreshArchitectureProjection()
            ReceiptArchiveResult(uid)
        }
    }

    /** Перенос покупок между известными профилями только внутри выбранных архивов текущего списка. */
    internal suspend fun replaceArchiveBuyer(expected: List<ArchivedList>, sourceId: String, targetId: String): String? =
        db.withTransaction {
            if (sourceId == targetId || targetId.isBlank() || expected.isEmpty())
                return@withTransaction "Выберите разных покупателей"
            if (targetId != profile.id && dao.getUsers().none { it.id == targetId })
                return@withTransaction "Профиль не найден"
            val current = dao.getArchives().associateBy { it.uid }
            val selected = expected.distinctBy { it.uid }.map { previous ->
                val latest = current[previous.uid] ?: return@withTransaction "Архив не найден"
                if (latest.items != previous.items || latest.buyers != previous.buyers ||
                    latest.purchaseEvents != previous.purchaseEvents || latest.quantities != previous.quantities)
                    return@withTransaction "Архив изменился. Откройте редактор заново"
                latest
            }
            if (selected.none { sourceId in archivePurchaseBuyerIds(it) })
                return@withTransaction "Покупки пользователя не найдены"
            selected.flatMap { it.events }.mapNotNull(::decodePurchaseEvent)
                .maxOfOrNull { it.revisedAt }?.let(com.mok.buylist.sync.MutationClock::observe)
            val revisedAt = com.mok.buylist.sync.MutationClock.next()
            // Сначала проверяем весь набор, чтобы не сохранить частичную замену.
            val updated = selected.map { archive ->
                reassignArchiveBuyer(archive, sourceId, targetId, revisedAt)
                    ?: return@withTransaction "В выбранных архивах есть старые покупки без идентификатора. Изменения не сохранены."
            }
            updated.zip(selected).filter { (new, old) -> new != old }.forEach { (new, _) -> dao.updateArchived(new) }
            refreshArchitectureProjection()
            null
        }

    private class RejectedArchiveMutation(val reason: String) : RuntimeException(reason)

    /** Error strings are normal UI results, but must still roll back prepared catalog writes. */
    internal suspend fun commitArchiveMutation(operation: suspend () -> String?): String? = try {
        db.withTransaction {
            operation()?.let { throw RejectedArchiveMutation(it) }
            null
        }
    } catch (rejected: RejectedArchiveMutation) {
        rejected.reason
    }

    internal suspend fun editArchivePurchase(expected: ArchivedList, eventId: String?, name: String, barcode: String,
        storeName: String, price: Long?, quantity: Int, grams: Int?, selectedLentaId: Long? = null, selectedCustomId: String? = null): String? = db.withTransaction {
        if (quantity !in 1..999 || (grams != null && (grams !in 1..999000 || quantity != 1)) || (price != null && price < 0))
            return@withTransaction "Проверьте цену и количество"
        val current = dao.getArchives().firstOrNull { it.uid == expected.uid } ?: return@withTransaction "Поход не найден"
        if (current.purchaseEvents != expected.purchaseEvents || current.items != expected.items)
            return@withTransaction "Архив изменился. Откройте редактор заново"
        if (selectedLentaId != null && selectedCustomId != null) return@withTransaction "Выберите один товар"
        val chosenLenta = if (eventId == null) selectedLentaId?.let { dao.findLentaProduct(it) } else null
        val chosenCustom = if (eventId == null) selectedCustomId?.let { id -> dao.getCustomProducts().firstOrNull { it.id == id && !it.deleted } } else null
        if (eventId == null && ((selectedLentaId != null && chosenLenta == null) || (selectedCustomId != null && chosenCustom == null)))
            return@withTransaction "Товар не найден"
        val selectedWeighted = chosenLenta?.isWeighted ?: chosenCustom?.isWeighted
        if (selectedWeighted != null && selectedWeighted != (grams != null))
            return@withTransaction "Единица измерения товара изменилась"
        val store = activePurchaseStore(normalizeName(storeName).take(100), com.mok.buylist.sync.MutationClock.next())
            ?: return@withTransaction "Выберите действующий магазин"
        val now = com.mok.buylist.sync.MutationClock.next()
        if (eventId == null) {
            val id = UUID.randomUUID().toString()
            val (productId, ownId) = when {
                chosenLenta != null -> chosenLenta.id to ""
                chosenCustom != null -> null to chosenCustom.id
                else -> archiveCatalogProduct(name, barcode, grams != null, store.id, "manual-archive:$id", price)
            }
            val event = PurchaseEvent(id, productId, chosenLenta?.name ?: chosenCustom?.name ?: normalizeName(name), price, "manual", quantity, current.completedAt,
                profile.id, "", "", 0, weightGrams = grams, customProductId = ownId, storeId = store.id, revisedAt = now)
            attachBoughtProductToStore(store.id, productId?.let { "lenta:$it" } ?: customKey(ownId), now)
            dao.updateArchived(current.copy(items = (current.names + event.name).joinToString("\n"), itemCount = current.names.size + 1,
                buyers = (current.buyerIds + event.buyer).joinToString("\n"), quantities = (current.counts + quantity).joinToString("\n"),
                purchaseEvents = (current.events + encodePurchaseEvent(event)).joinToString("\n")))
        } else {
            val index = current.events.indexOfFirst { decodePurchaseEvent(it)?.id == eventId }
            if (index < 0) return@withTransaction "Покупка не найдена"
            val event = checkNotNull(decodePurchaseEvent(current.events[index]))
            val revised = amendPurchaseEvent(current.events[index], price, store.id, now, quantity, grams, replaceUnit = true)
                ?: return@withTransaction "Не удалось изменить покупку"
            val events = current.events.toMutableList().apply { set(index, revised) }
            val counts = current.counts.toMutableList().apply { set(index, quantity) }
            attachBoughtProductToStore(store.id, event.productId?.let { "lenta:$it" } ?: event.customProductId.takeIf { it.isNotBlank() }?.let(::customKey).orEmpty(), now)
            dao.updateArchived(current.copy(purchaseEvents = events.joinToString("\n"), quantities = counts.joinToString("\n")))
        }
        refreshArchitectureProjection()
        null
    }

    internal suspend fun saveReceiptLink(uid: String, receipt: ReceiptDocument, index: Int, key: String): Boolean = db.withTransaction {
        val rows = dao.getReceipts().filterNot { it.deleted }
        val selected = rows.firstOrNull { it.key == receipt.key && it.archiveUid == uid } ?: return@withTransaction false
        val archive = dao.getArchives().firstOrNull { it.uid == uid } ?: return@withTransaction false
        if (!selected.matchesDocument(receipt)) return@withTransaction false
        if (index !in receiptLines(receipt).indices) return@withTransaction false
        val links = dao.getReceiptLinks()
        val ids = key.split('|').filter { it.isNotBlank() }.toSet()
        val available = availableReceiptPurchases(archive, selected, rows, links, emptyMap()).flatMapTo(HashSet()) { it.events.map { event -> event.id } }
        if (!available.containsAll(ids) || links.any { it.receiptKey == receipt.key && it.lineIndex != index && it.ids.any(ids::contains) })
            return@withTransaction false
        dao.upsertReceiptLinks(listOf(StoredReceiptLink(receipt.key, index, ids.sorted().joinToString("|"), com.mok.buylist.sync.MutationClock.next())))
        refreshArchitectureProjection()
        true
    }

    internal suspend fun addReceiptPurchase(uid: String, receipt: ReceiptDocument, index: Int, productId: Long?, customId: String?, newName: String?, newBarcode: String, weighted: Boolean): String? = db.withTransaction {
        val current = dao.getArchives().firstOrNull { it.uid == uid } ?: return@withTransaction "Поход не найден"
        val attached = dao.getReceipts().firstOrNull { it.key == receipt.key && it.archiveUid == uid && !it.deleted }
            ?: return@withTransaction "Чек не прикреплён"
        if (!attached.matchesDocument(receipt)) return@withTransaction "Фискальные данные чека изменились"
        if (attached.storeId.isBlank()) return@withTransaction "Укажите магазин чека"
        val raw = receiptLines(receipt).getOrNull(index) ?: return@withTransaction "Позиция не найдена"
        val line = if (raw.unit == -1) raw.copy(unit = if (weighted) 11 else 0) else raw
        if (!line.supported || line.weighted != weighted || line.computedTotal() != line.sum) return@withTransaction "Проверьте единицу продажи, цену и сумму чека"
        val eventId = receiptEntryId(receipt, index)
        if (dao.getTombstones().any { it.kind == TombKind.ARCHIVE.code &&
                it.target == com.mok.buylist.sync.archivePurchaseDeletionKey(eventId) })
            return@withTransaction "Эта покупка была удалена"
        if (dao.getArchives().any { archive -> archive.events.any { decodePurchaseEvent(it)?.id == eventId } }) return@withTransaction "Позиция уже добавлена в архив"
        val now = com.mok.buylist.sync.MutationClock.next()
        if (productId != null && customId != null) return@withTransaction "Выберите один товар"
        val selected = productId?.let { "lenta:$it" } ?: customId?.let(::customKey)
        val chosenName = if (selected == null) normalizeName(newName.orEmpty()) else line.name
        if (chosenName.isBlank()) return@withTransaction "Выберите товар"
        val code = newBarcode.trim().ifBlank { line.barcode }
        val (linkedLentaId, linkedCustomId) = try {
            archiveCatalogProduct(chosenName.take(MAX_CUSTOM_PRODUCT_NAME_LENGTH), code, weighted, attached.storeId,
                "receipt-product:" + receipt.key + ":" + index, line.price, selected)
        } catch (e: IllegalArgumentException) {
            return@withTransaction e.message ?: "Проверьте выбранный товар"
        } catch (e: IllegalStateException) {
            return@withTransaction e.message ?: "Выберите товар"
        }
        if (current.events.mapNotNull(::decodePurchaseEvent).any { event ->
            ((linkedLentaId != null && event.productId == linkedLentaId) ||
                (linkedCustomId.isNotBlank() && event.customProductId == linkedCustomId)) &&
                (event.weightGrams != null) != weighted }) {
            error("Этот товар уже есть в архиве с другой единицей продажи. Выберите его для исправления.")
        }
        val name = receiptPurchaseCatalogName(linkedLentaId, linkedCustomId, line.name)
        val store = attached.storeId
        val event = PurchaseEvent(eventId, linkedLentaId, name, line.price, "receipt", line.quantity ?: 1,
            current.completedAt, profile.id, "", "", 0, weightGrams = line.grams, customProductId = linkedCustomId, storeId = store, revisedAt = now)
        dao.updateArchived(current.copy(items = (current.names + name).joinToString("\n"), itemCount = current.names.size + 1,
            buyers = (current.buyerIds + profile.id).joinToString("\n"), quantities = (current.counts + event.quantity).joinToString("\n"),
            purchaseEvents = (current.events + encodePurchaseEvent(event)).joinToString("\n")))
        attachBoughtProductToStore(store, linkedLentaId?.let { "lenta:$it" } ?: customKey(linkedCustomId), now)
        dao.upsertReceiptLinks(listOf(StoredReceiptLink(receipt.key, index, event.id, now)))
        refreshArchitectureProjection()
        null
    }

    internal suspend fun splitReceiptPurchase(expected: ArchivedList, receipt: ReceiptDocument, index: Int, eventId: String): String? = db.withTransaction {
        val current = dao.getArchives().firstOrNull { it.uid == expected.uid } ?: return@withTransaction "Поход не найден"
        if (current.purchaseEvents != expected.purchaseEvents) return@withTransaction "Покупки изменились"
        val rows = dao.getReceipts()
        val selected = rows.firstOrNull { it.key == receipt.key && it.archiveUid == expected.uid && !it.deleted } ?: return@withTransaction "Чек не найден"
        if (!selected.matchesDocument(receipt)) return@withTransaction "Фискальные данные чека изменились"
        if (selected.storeId.isBlank()) return@withTransaction "Укажите магазин чека"
        val links = dao.getReceiptLinks()
        val candidate = availableReceiptPurchases(current, selected, rows, links, emptyMap()).singleOrNull { it.events.size == 1 && it.events.single().id == eventId }
            ?: return@withTransaction "Покупка уже связана с другим чеком"
        if (links.any { it.receiptKey == selected.key && it.lineIndex != index && eventId in it.ids }) return@withTransaction "Покупка уже привязана к другой позиции"
        val original = candidate.events.single()
        val line = receiptLines(receipt).getOrNull(index)?.forCandidate(candidate) ?: return@withTransaction "Позиция не найдена"
        if (!canSplitReceiptLine(line, candidate)) return@withTransaction "Не удалось разделить покупку"
        val id = receiptEntryId(receipt, index)
        if (id == eventId || dao.getArchives().any { it.events.any { encoded -> decodePurchaseEvent(encoded)?.id == id } } ||
            dao.getTombstones().any { it.kind == TombKind.ARCHIVE.code && it.target == com.mok.buylist.sync.archivePurchaseDeletionKey(id) })
            return@withTransaction "Позиция уже импортирована"
        val at = com.mok.buylist.sync.MutationClock.next()
        val remainder = original.copy(quantity = if (line.weighted) 1 else original.quantity - checkNotNull(line.quantity),
            weightGrams = if (line.weighted) checkNotNull(original.weightGrams) - checkNotNull(line.grams) else null, revisedAt = at)
        val portion = original.copy(id = id, quantity = line.quantity ?: 1, weightGrams = line.grams,
            unitPrice = line.price, priceType = "receipt", storeId = selected.storeId, revisedAt = at)
        val pos = current.events.indexOfFirst { decodePurchaseEvent(it)?.id == eventId }
        val events = current.events.toMutableList().apply { set(pos, encodePurchaseEvent(remainder)); add(encodePurchaseEvent(portion)) }
        val counts = current.counts.toMutableList().apply { set(pos, remainder.quantity); add(portion.quantity) }
        dao.updateArchived(current.copy(items = (current.names + portion.name).joinToString("\n"), itemCount = current.names.size + 1,
            buyers = (current.buyerIds + portion.buyer).joinToString("\n"), quantities = counts.joinToString("\n"), purchaseEvents = events.joinToString("\n")))
        dao.upsertReceiptLinks(listOf(StoredReceiptLink(selected.key, index, id, at)))
        refreshArchitectureProjection()
        null
    }

    internal suspend fun detachReceipt(uid: String, key: String): Boolean = db.withTransaction {
        val row = dao.getReceipts().firstOrNull { it.key == key && it.archiveUid == uid && !it.deleted } ?: return@withTransaction false
        val at = com.mok.buylist.sync.MutationClock.next()
        dao.upsertReceipts(listOf(row.copy(updatedAt = at, deleted = true)))
        dao.upsertReceiptLinks(dao.getReceiptLinks().filter { it.receiptKey == key }.map { it.copy(eventIds = "", updatedAt = at) })
        refreshArchitectureProjection()
        true
    }

    internal suspend fun applyReceiptCorrections(expected: ArchivedList, changes: List<ReceiptChange>, receipt: ReceiptDocument? = null, confirmed: Map<Int, String> = emptyMap()): String? = db.withTransaction {
        if ((changes.isEmpty() && confirmed.isEmpty()) || changes.map { it.eventId }.distinct().size != changes.size)
            return@withTransaction "Нет корректных изменений"
        val current = dao.getArchives().firstOrNull { it.uid == expected.uid }
            ?: return@withTransaction "Поход не найден"
        if (current.purchaseEvents != expected.purchaseEvents || current.quantities != expected.quantities)
            return@withTransaction "Покупки изменились. Проверьте чек ещё раз"
        val selected = receipt?.let { document -> dao.getReceipts().firstOrNull { it.key == document.key && it.archiveUid == expected.uid && !it.deleted } }
        if (receipt != null && (selected == null || selected.storeId.isBlank())) return@withTransaction "Укажите магазин чека"
        if (selected != null) {
            if (receipt == null || !selected.matchesDocument(receipt)) return@withTransaction "Фискальные данные чека изменились"
            val ids = confirmed.values.flatMap { it.split("|").filter(String::isNotBlank) }
            val rows = dao.getReceipts(); val links = dao.getReceiptLinks()
            val candidates = availableReceiptPurchases(current, selected, rows, links, emptyMap())
            val lines = receiptLines(receipt)
            val multiple = rows.count { !it.deleted && it.archiveUid == expected.uid } > 1
            if (ids.distinct().size != ids.size || confirmed.keys.any { it !in lines.indices } || changes.any { it.eventId !in ids }) return@withTransaction "Проверьте соответствия"
            val verified = confirmed.flatMap { (index, key) ->
                val candidate = candidates.firstOrNull { it.key == key } ?: return@withTransaction "Покупки уже связаны с другим чеком"
                val comparison = compareMultiReceiptLine(lines[index], candidate, multiple)
                comparison.changes ?: return@withTransaction "Проверьте количество и вес"
            }
            if (verified.toSet() != changes.toSet()) return@withTransaction "Сверка изменилась. Проверьте ещё раз"
            if (links.any { it.receiptKey == selected.key && it.lineIndex !in confirmed && it.ids.any(ids::contains) }) return@withTransaction "Покупка уже привязана к другой позиции"
        }
        val byId = changes.associateBy { it.eventId }
        val applied = HashSet<String>()
        val counts = current.counts.toMutableList()
        val events = current.events.mapIndexed { index, encoded ->
            val original = decodePurchaseEvent(encoded) ?: return@mapIndexed encoded
            val change = byId[original.id] ?: return@mapIndexed encoded
            com.mok.buylist.sync.MutationClock.observe(original.revisedAt)
            val amended = amendPurchaseEvent(encoded, change.price, selected?.storeId ?: original.storeId,
                com.mok.buylist.sync.MutationClock.next(), change.quantity, change.grams, change.replaceUnit)
                ?: return@withTransaction "Не удалось исправить покупку"
            counts[index] = checkNotNull(decodePurchaseEvent(amended)).quantity
            applied += original.id
            amended
        }
        if (applied.size != changes.size) return@withTransaction "Не все покупки найдены"
        dao.updateArchived(current.copy(purchaseEvents = events.joinToString("\n"),
            quantities = counts.joinToString("\n")))
        if (selected != null) {
            val at = com.mok.buylist.sync.MutationClock.next()
            dao.upsertReceiptLinks(confirmed.map { (index, key) -> StoredReceiptLink(selected.key, index, key, at) })
        }
        refreshArchitectureProjection()
        null
    }

    internal suspend fun removeReceiptExtra(expected: ArchivedList, ids: Set<String>): String? = db.withTransaction {
        val current = dao.getArchives().firstOrNull { it.uid == expected.uid } ?: return@withTransaction "Поход не найден"
        if (current.purchaseEvents != expected.purchaseEvents || current.items != expected.items) return@withTransaction "Архив изменился. Проверьте ещё раз"
        val removed = current.names.indices.filter { decodePurchaseEvent(current.events[it])?.id in ids }
        if (ids.isEmpty() || removed.size != ids.size || removed.size == current.names.size) return@withTransaction "Не удалось удалить позиции"
        val now = com.mok.buylist.sync.MutationClock.next()
        dao.upsertTombstones(ids.map { tomb(TombKind.ARCHIVE, com.mok.buylist.sync.archivePurchaseDeletionKey(it), now) })
        val kept = current.names.indices.filter { it !in removed }
        dao.updateArchived(current.copy(items = kept.map { current.names[it] }.joinToString("\n"), itemCount = kept.size,
            buyers = kept.map { current.buyerIds[it] }.joinToString("\n"), quantities = kept.map { current.counts[it] }.joinToString("\n"),
            purchaseEvents = kept.map { current.events[it] }.joinToString("\n")))
        retireDeletedReceiptReservations()
        refreshArchitectureProjection()
        null
    }

    fun observeArchive(): Flow<List<ArchivedList>> = dao.observeArchive()

    /** Read the materialized rows from a consistent transaction. Legacy archive
     * readers remain available while old snapshots and current clients coexist.
     * An archive edit invalidates this stream; the UI also checks each raw event.
     */
    internal fun observeArchivedPurchaseProjection(): Flow<List<PurchaseProjection>> =
        dao.observeArchive().map {
            db.withTransaction {
                refreshArchitectureProjection()
                dao.getPurchaseProjection().filter { it.kind == "bought" }
            }
        }

    fun observeBought(): Flow<List<ShoppingItem>> = dao.observeBought()

    suspend fun deleteArchived(id: Long) {
        db.withTransaction {
            val uid = dao.archiveUid(id) ?: return@withTransaction
            // Помечаем удаление раньше физического удаления строки. Не допускаем
            // повторного появления архивного списка от отставшего устройства.
            dao.upsertTombstone(tomb(TombKind.ARCHIVE, uid, com.mok.buylist.sync.MutationClock.next()))
            dao.deleteArchived(id)
            retireDeletedReceiptReservations()
            refreshArchitectureProjection()
        }
    }

    private fun tomb(kind: TombKind, key: String, at: Long) = Tombstone(kind.code, key, at)

    /**
     * Repeating a historical list must never silently discard a legacy item.
     * Items without a known catalog identity are recreated as personal products.
     */
    suspend fun repeatItems(
        names: List<String>, quantities: List<Int>, events: List<String> = emptyList(),
    ): RepeatItemsResult = db.withTransaction {
        val products = dao.getLentaProducts().associateBy { it.id }
        val custom = dao.getCustomProducts().associateBy { it.id }
        val links = dao.getStoreProducts()
        val redirects = currentCatalogRedirects()
        val identities = receiptAwareCatalogIdentities(products.values.map { it.toProduct() }, custom.values.toList(),
            dao.getProductBarcodes(), dao.getCustomProductBarcodes(), redirects,
            links, standardStoreDirectory(dao.getStores(), links))
        val catalogNames = catalogDisplayNames(products.values.map { it.toProduct() }, custom.values.toList(), identities, redirects)
        archiveFinishedTrip()
        val active = dao.getItems().mapTo(hashSetOf()) { identities[it.nameKey] ?: it.nameKey }
        suspend fun insertKnown(key: String, name: String, productId: Long, customId: String,
            weighted: Boolean, count: Int, grams: Int?): Boolean {
            val identity = identities[key] ?: key
            if (identity in active) return false
            if (dao.findByKey(key)?.deleted == true) archiveFinishedTrip(allowRemaining = true)
            if (dao.findByKey(key) != null) return false
            val now = com.mok.buylist.sync.MutationClock.next()
            dao.insertItem(ShoppingItem(name = name, nameKey = key, productId = productId,
                customProductId = customId, createdAt = now, authorId = profile.id,
                quantity = if (weighted) 1 else count,
                weightGrams = if (weighted) grams?.takeIf { it in 1..999000 } ?: 1000 else null))
            active.add(identity)
            return true
        }
        var added = 0
        names.forEachIndexed { index, name ->
            val event = decodePurchaseEvent(events.getOrElse(index) { "" })
            val count = quantities.getOrElse(index) { 1 }.coerceIn(1, 999)
            val originalKey = event?.customProductId?.takeIf { it.isNotBlank() }?.let(::customKey)
                ?: event?.productId?.let { "lenta:$it" }
            val target = originalKey?.let { key ->
                (identities[key] ?: key).takeIf { it in catalogNames } ?: key
            }
            val id = target?.takeIf { it.startsWith("lenta:") }?.removePrefix("lenta:")?.toLongOrNull()
            val savedCustom = target?.takeIf { it.startsWith("custom:") }?.removePrefix("custom:")?.let(custom::get)?.takeUnless { it.deleted }
            val savedLenta = id?.let(products::get)
            val success = when {
                savedCustom != null -> insertKnown(customKey(savedCustom.id), savedCustom.name, 0, savedCustom.id, savedCustom.isWeighted, count, event?.weightGrams)
                savedLenta != null -> insertKnown("lenta:${savedLenta.id}", savedLenta.name, savedLenta.id, "", savedLenta.isWeighted == true, count, event?.weightGrams)
                id != null -> {
                    val restored = LentaProduct(id, name, "", "", "", "", "", "", channel = "locc")
                    catalog.save(restored)
                    addProductInternal(restored, count, null, false)
                }
                else -> {
                    // Older backups may have no product ID, or the personal
                    // product may have been deleted from the current catalog.
                    val created = addManualProduct(name,
                        isWeighted = event?.weightGrams != null)
                    if (created) {
                        val matching = dao.getItems().firstOrNull {
                            nameKeyOf(it.name) == nameKeyOf(name) && it.customProductId.isNotBlank()
                        }
                        if (matching != null && event?.weightGrams == null)
                            setQuantity(matching.id, count)
                    }
                    created
                }
            }
            if (success) {
                added++
                if (event?.weightGrams != null && savedCustom == null && savedLenta == null) {
                    val item = dao.getItems().firstOrNull {
                        (savedCustom != null && it.customProductId == savedCustom.id) ||
                            (id != null && it.productId == id) ||
                            (id == null && nameKeyOf(it.name) == nameKeyOf(name))
                    }
                    item?.let {
                        require(event.weightGrams in 1..999000)
                        com.mok.buylist.sync.MutationClock.observe(it.updatedAt)
                        dao.setWeight(it.id, event.weightGrams, com.mok.buylist.sync.MutationClock.next(), profile.id)
                    }
                }
            }
        }
        RepeatItemsResult(added, names.size - added)
    }.also { refreshWidget() }

    /** Вызывать внутри транзакции. @return true, если список перенесён в архив. */
    private suspend fun archiveFinishedTrip(allowRemaining: Boolean = false): Boolean {
        if (!allowRemaining && dao.countActive() != 0) return false
        val bought = dao.getBought()
        if (bought.isEmpty()) return false
        // Время похода фиксируется один раз — в момент завершения списка.
        val trip = computeTripTime(bought.map { it.updatedAt })
        val lastPurchaseAt = bought.maxOf { it.updatedAt }
        val completedAt = if (allowRemaining) maxOf(com.mok.buylist.sync.MutationClock.next(), lastPurchaseAt) else lastPurchaseAt
        val uid = archiveUidOf(lastPurchaseAt, bought.map { it.nameKey })
        // Тот же список мог уже прийти от второго телефона: заводить вторую запись не нужно.
        if (dao.archiveIdByUid(uid) == null) {
            val address = selectedLentaAddress()
            val products = dao.getLentaProducts().associateBy { it.id }
            val remaining = if (allowRemaining) dao.getItems() else emptyList()
            val remainingSnapshots = remaining.map { item ->
                val product = products[item.productId]?.toProduct()?.takeIf {
                    address.isNotBlank() && it.address == address && it.channel == "locc"
                }
                val store = item.plannedStoreId.ifBlank { item.plannedPriceStoreId }
                val price = store.takeIf { it.isNotBlank() }?.let {
                    val key = if (item.customProductId.isNotBlank()) customKey(item.customProductId) else "lenta:${item.productId}"
                    latestStorePrice(key, it) ?: item.plannedPriceKopecks?.takeIf { _ -> item.plannedPriceStoreId == it }
                }
                purchaseEvent(item, product.takeIf { store.isBlank() || store == lentaStoreId() },
                    com.mok.buylist.sync.MutationClock.next(), "", price, storeId = store)
            }
            dao.insertArchived(
                ArchivedList(
                    completedAt = completedAt,
                    itemCount = bought.size,
                    items = bought.joinToString("\n") { it.name },
                    tripMillis = trip.millis,
                    visits = trip.visits,
                    uid = uid,
                    buyers = bought.joinToString("\n") { it.authorId },
                    quantities = bought.joinToString("\n") { it.quantity.toString() },
                    purchaseEvents = bought.joinToString("\n") { it.purchaseEvent },
                    remainingEvents = "v1|" + remainingSnapshots.joinToString("\n"),
                ),
            )
        }
        // Купленное стирается из списка; надгробие не даёт второму телефону вернуть его при обмене.
        dao.upsertTombstones(bought.map { tomb(TombKind.ITEM, it.nameKey, completedAt) })
        dao.purgeBought()
        refreshArchitectureProjection()
        return true
    }

    // --- Обмен между телефонами (QR) ---

    /** Всё, чем делимся со вторым телефоном, одним согласованным снимком. */
    suspend fun exportSnapshot(): Snapshot = db.withTransaction {
        buildSnapshot().also { snapshot ->
            ArchitectureProjection(db, scopeId).refresh { snapshot }
            com.mok.buylist.sync.MutationClock.observe(snapshot)
        }
    }

    /** Чтение для фонового обмена не сканирует старые файлы чеков и не
     * перестраивает производные таблицы под блокировкой рабочей базы. */
    internal suspend fun exportSyncSnapshot(): Snapshot = db.withTransaction {
        buildSnapshot(importLegacyReceipts = false).also {
            com.mok.buylist.sync.MutationClock.observe(it)
        }
    }

    /** V3 list exchange never reads or serializes the shared catalog. */
    internal suspend fun exportListSyncSnapshot(): Snapshot = db.withTransaction {
        buildSnapshot(importLegacyReceipts = false, includeCatalog = false).also {
            com.mok.buylist.sync.MutationClock.observe(it)
        }
    }

    internal suspend fun applyRemoteList(remote: Snapshot, refreshProjection: Boolean): SyncSummary {
        require(scopeId.isNotBlank()) { "V3 list writes require a scoped account workspace" }
        val summary = db.withTransaction {
            val local = buildSnapshot(importLegacyReceipts = false, includeCatalog = false)
            val incoming = SharedCatalog.listOnly(remote)
            com.mok.buylist.sync.MutationClock.observe(local)
            com.mok.buylist.sync.MutationClock.observe(incoming)
            val merged = SyncMerge.merge(local, incoming)
            write(merged, includeCatalog = false)
            if (refreshProjection) refreshArchitectureProjection()
            summarize(local, merged)
        }
        if (refreshProjection) refreshWidget()
        return summary
    }

    internal suspend fun refreshArchitectureProjection() =
        ArchitectureProjection(db, scopeId).refresh { buildSnapshot(importLegacyReceipts = false) }

    internal fun normalizationQueue(namespace: String) = ReceiptNormalizationQueue(context, namespace, db)
    internal fun observeNormalizationEvidence() = dao.observeNormalizationEvidence()

    /** A provider lookup may finish after a user edited or deleted its source.
     * Store the evidence only for the exact still-eligible revision. */
    internal suspend fun saveNormalizationEvidence(expected: CustomProduct,
        evidence: NormalizationEvidence): Boolean = db.withTransaction {
        if (receiptProviderChainForProduct(expected) != evidence.provider ||
            evidence.sourceKey != customKey(expected.id) || evidence.sourceUpdatedAt != expected.updatedAt)
            return@withTransaction false
        dao.upsertNormalizationEvidence(evidence)
        true
    }

    internal fun listChangeOutbox(userId: String, listId: String): ListChangeOutbox {
        require(accountId == userId) { "List outbox must belong to the authenticated workspace" }
        return ListChangeOutbox(db, userId, listId, scopeId)
    }

    private suspend fun buildCatalogSnapshot(): Snapshot = Snapshot(
        products = dao.getLentaProducts(),
        productBarcodes = dao.getProductBarcodes(),
        customProducts = dao.getCustomProducts(),
        stores = dao.getStores(),
        customProductBarcodes = dao.getCustomProductBarcodes(),
        storeProducts = dao.getStoreProducts(),
        tombs = dao.getTombstones().filter { it.kind == TombKind.PRODUCT.code }
            .map { SyncTomb(TombKind.PRODUCT, it.target, it.deletedAt) },
    )

    private data class CachedCatalogExport(val sequence: Long, val snapshot: Snapshot)
    @Volatile private var cachedCatalogExport: CachedCatalogExport? = null

    /** A cache hit is legal only when the durable outbox is installed.
     * Check both pending changes and the acknowledged boundary in the same
     * read transaction. No cache is shared across repositories or accounts. */
    internal suspend fun exportSharedCatalog(): Snapshot = db.withTransaction {
        val scope = dao.getListOutboxScope()
        val sequence = scope?.takeIf { scopeId.isEmpty() && it.listId != "account-catalog" }
            ?.let { maxOf(it.acknowledgedSequence, dao.catalogOutboxWatermark() ?: 0L) }
        val cached = cachedCatalogExport
        if (sequence != null && cached?.sequence == sequence) return@withTransaction cached.snapshot
        SharedCatalog.only(buildCatalogSnapshot()).also {
            com.mok.buylist.sync.MutationClock.observe(it)
            if (sequence != null) cachedCatalogExport = CachedCatalogExport(sequence, it)
        }
    }

    /** Account hub storage. The caller passes the final merged metadata-only
     * snapshot while holding the hub transaction. No personal records are written.
     */
    internal suspend fun replaceAccountCatalog(source: Snapshot, localContext: Snapshot? = null) = db.withTransaction {
        require(source == SharedCatalog.only(source)) { "Account catalog contains private list data" }
        val local = buildCatalogSnapshot()
        writeCatalog(SharedCatalog.withLocalPrices(source, localContext ?: local), local)
        val delta = snapshotRowDelta(dao.getTombstones().filter { it.kind == TombKind.PRODUCT.code },
            source.tombs.map { Tombstone(it.kind.code, it.key, it.at) }) { it.kind to it.target }
        dao.deleteTombstoneRows(delta.removed)
        dao.upsertTombstones(delta.changed)
    }

    /** Catalog-only transaction: do not rewrite items, buyers, archives or receipts. */
    internal suspend fun applySharedCatalog(remote: Snapshot, onChange: () -> Unit = {}) =
        applyProtectedSharedCatalog(remote, com.mok.buylist.sync.CatalogCardProtection(), onChange)

    internal suspend fun applyProtectedSharedCatalog(
        remote: Snapshot, protection: com.mok.buylist.sync.CatalogCardProtection, onChange: () -> Unit = {},
        serverRedirects: List<SyncTomb> = emptyList(),
    ) = db.withTransaction {
        val local = buildCatalogSnapshot()
        val cleanRemote = SharedCatalog.only(remote)
        com.mok.buylist.sync.MutationClock.observe(local)
        com.mok.buylist.sync.MutationClock.observe(cleanRemote)
        // Серверное решение заменяет конфликтующие локальные маркеры до слияния,
        // иначе устаревшая связь может заблокировать подтверждённое объединение.
        val protectedLocal = withServerCatalogRedirects(local, serverRedirects)
        val protectedRemote = withServerCatalogRedirects(cleanRemote, serverRedirects)
        val merged = withServerCatalogRedirects(
            enforceCatalogRedirects(protection.apply(SharedCatalog.merge(protectedLocal, protectedRemote))),
            serverRedirects)
        if (merged != SharedCatalog.merge(local, local) || enforceCatalogRedirects(local) != local ||
            SharedCatalog.sanitizeLegacyResidue(local) != local) {
            onChange()
            writeCatalog(SharedCatalog.withLocalPrices(merged, local), local)
            val delta = snapshotRowDelta(dao.getTombstones().filter { it.kind == TombKind.PRODUCT.code },
                merged.tombs.map { Tombstone(it.kind.code, it.key, it.at) }) { it.kind to it.target }
            dao.deleteTombstoneRows(delta.removed)
            dao.upsertTombstones(delta.changed)
        }
    }

    /** A consistent local preflight; never rewrite IDs or import legacy files during an audit. */
    internal suspend fun catalogIdentityPreflight(): CatalogUuidInventory = db.withTransaction {
        catalogUuidInventory(buildSnapshot(importLegacyReceipts = false), dao.getAllOutletPrices())
    }

    /** Preserve raw archive rows for reconciliation; decoded snapshot adapters can hide malformed trailing rows. */
    internal suspend fun purchaseHistoryPreflight(): PurchaseHistoryInventory = db.withTransaction {
        purchaseHistoryInventory(dao.getArchives(), dao.getReceipts(), dao.getReceiptLinks())
    }

    internal suspend fun refreshSharedListPrices(refreshedLentaId: Long? = null): Boolean = db.withTransaction {
        val candidates = dao.getItems().filter {
            if (refreshedLentaId == null) it.plannedPriceKopecks == null
            else it.productId == refreshedLentaId &&
                (it.plannedStoreId.isBlank() || it.plannedStoreId == lentaStoreId())
        }
        if (candidates.isEmpty()) return@withTransaction false
        val address = selectedLentaAddress()
        var changed = false
        for (item in candidates) {
            val store = item.plannedStoreId.ifBlank { item.plannedPriceStoreId.ifBlank {
                if (item.productId > 0) lentaStoreId() else ""
            } }
            if (store.isBlank()) continue
            val price = if (item.productId > 0 && store == lentaStoreId()) {
                val product = dao.findLentaProduct(item.productId)?.toProduct() ?: continue
                latestLentaQuote(listOf(product), address, product.isWeighted)?.priceKopecks
            } else continue
            if (price == null) continue
            if (price == item.plannedPriceKopecks && store == item.plannedPriceStoreId) continue
            com.mok.buylist.sync.MutationClock.observe(item.updatedAt)
            dao.updateItem(item.copy(plannedPriceKopecks = price, plannedPriceStoreId = store,
                updatedAt = com.mok.buylist.sync.MutationClock.next()))
            changed = true
        }
        changed
    }

    private suspend fun buildSnapshot(importLegacyReceipts: Boolean = true, includeCatalog: Boolean = true): Snapshot {
        if (importLegacyReceipts) migrateLegacyReceipts()
        if (importLegacyReceipts) refreshSharedListPrices()
        return Snapshot(
            receipts = dao.getReceipts(), receiptLinks = dao.getReceiptLinks(),
            products = if (includeCatalog) dao.getLentaProducts() else emptyList(),
            productBarcodes = if (includeCatalog) dao.getProductBarcodes() else emptyList(),
            customProducts = if (includeCatalog) dao.getCustomProducts() else emptyList(),
            stores = if (includeCatalog) dao.getStores() else emptyList(),
            customProductBarcodes = if (includeCatalog) dao.getCustomProductBarcodes() else emptyList(),
            storeProducts = if (includeCatalog) dao.getStoreProducts() else emptyList(),
            users = dao.getUsers().map { SyncUser(it.id, it.name, it.updatedAt) },
            items = dao.getAllItems().map { SyncItem(it.name, it.createdAt, it.updatedAt, it.deleted, it.authorId, it.quantity, it.purchaseEvent, it.productId, it.weightGrams, it.customProductId, it.plannedStoreId, it.plannedStoreAt, it.plannedPriceKopecks, it.plannedPriceStoreId) },
            archives = dao.getArchives().map { list ->
                SyncArchive(
                    uid = list.uid,
                    completedAt = list.completedAt,
                    names = list.names,
                    buyers = list.buyerIds,
                    tripMillis = list.tripMillis,
                    visits = list.visits,
                    quantities = list.counts,
                    purchaseEvents = list.events,
                    remainingEvents = list.remainingEvents,
                )
            },
            tombs = dao.getTombstones().filter { includeCatalog || it.kind != TombKind.PRODUCT.code }.mapNotNull { row ->
                TombKind.fromCode(row.kind)?.let { SyncTomb(it, row.target, row.deletedAt) }
            },
        )
    }

    /**
     * Сливает данные второго телефона с локальными и записывает результат. Слияние делается над свежим снимком
     * внутри транзакции, поэтому правки, сделанные пока шёл обмен, не теряются.
     */
    suspend fun applyRemote(remote: Snapshot, preserveLocalOutletPrices: Boolean = false,
        refreshProjection: Boolean = true): SyncSummary {
        val summary = db.withTransaction {
            val local = buildSnapshot()
            com.mok.buylist.sync.MutationClock.observe(local)
            com.mok.buylist.sync.MutationClock.observe(remote)
            val merged = SyncMerge.merge(local, remote)
            val prepared = if (preserveLocalOutletPrices || scopeId.isNotEmpty())
                merged.copy(products = SharedCatalog.withLocalPrices(SharedCatalog.only(merged), local).products)
            else merged
            write(prepared)
            if (refreshProjection) refreshArchitectureProjection()
            summarize(local, prepared)
        }
        // НЕ завершаем поход автоматически во время сетевого обмена.
        // Второе устройство может ещё передавать незавершённые позиции;
        // преждевременная архивация создаёт надгробия и стирает текущий список.
        refreshWidget()
        return summary
    }

    // --- Откат обмена ---

    private val undoMutex = Mutex()

    /** The old unscoped undo-sync.bin is deliberately never read: its owner is unknown. */
    private fun undoFile(): android.util.AtomicFile {
        val namespace = (storageNamespace ?: db.openHelper.databaseName ?: "memory") + ":" + profile.id
        val suffix = java.security.MessageDigest.getInstance("SHA-256")
            .digest(namespace.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        return android.util.AtomicFile(File(context.filesDir, "undo-sync-$suffix.bin"))
    }

    private fun undoAge(file: android.util.AtomicFile): Long? {
        val base = file.baseFile
        if (!base.exists()) return null
        return (System.currentTimeMillis() - base.lastModified()).takeIf { it in 0..UNDO_WINDOW_MILLIS }
    }

    /** Запоминает состояние только текущего списка и профиля. */
    suspend fun saveUndoPoint() = undoMutex.withLock {
        val file = undoFile()
        val bytes = SyncCodec.encode(exportSnapshot())
        withContext(Dispatchers.IO) {
            val stream = file.startWrite()
            try {
                stream.write(bytes)
                file.finishWrite(stream)
            } catch (failure: Throwable) {
                file.failWrite(stream)
                throw failure
            }
        }
    }

    /** Сколько минут назад сделана точка отката; null — отменять нечего или время вышло. */
    fun undoAvailableMinutes(): Int? = undoAge(undoFile())?.let { (it / 60_000).toInt() }

    suspend fun undoLastSync(): Boolean = undoMutex.withLock {
        val file = undoFile()
        if (undoAge(file) == null) return@withLock false
        val snapshot = withContext(Dispatchers.IO) {
            try {
                SyncCodec.decode(file.readFully())
            } catch (_: SyncFormatException) {
                null
            } catch (_: java.io.IOException) {
                null
            }
        } ?: return@withLock false
        // Never restore a snapshot after the profile has changed during the read.
        if (file.baseFile != undoFile().baseFile) return@withLock false
        db.withTransaction {
            // Undo is list-local. It must not roll back a shared catalog edited
            // by another list after the undo point was created.
            if (scopeId.isEmpty()) write(snapshot)
            else {
                val catalog = buildCatalogSnapshot()
                val privateState = SharedCatalog.listOnly(snapshot)
                write(privateState.copy(products = catalog.products,
                    productBarcodes = catalog.productBarcodes, customProducts = catalog.customProducts,
                    stores = catalog.stores, customProductBarcodes = catalog.customProductBarcodes,
                    storeProducts = catalog.storeProducts, tombs = privateState.tombs + catalog.tombs))
            }
        }
        withContext(Dispatchers.IO) { file.delete() }
        finishTripIfDone()
        refreshWidget()
        true
    }

    // --- Резервная копия ---

    /** Все данные одним файлом: владелец и снимок, тот же, что идёт по QR. */
    suspend fun exportBackup(): ByteArray {
        val me = profile.profile.value
        return BackupCodec.encode(BackupContents(me?.id.orEmpty(), me?.name.orEmpty(), exportSnapshot()))
    }

    /**
     * Сливает копию с текущими данными. [asMe] — копия сделана этим же человеком на другом телефоне: тогда прежний
     * идентификатор становится моим, и покупки из копии остаются «моими», а не чужого пользователя с тем же именем.
     */
    suspend fun restoreBackup(contents: BackupContents, asMe: Boolean): SyncSummary {
        val adopt = asMe && contents.ownerId.isNotEmpty() && contents.ownerId != profile.id
        // A cloud profile is bound to the authenticated account, never the ID in a file.
        require(!adopt || accountId == null) { "В облачном списке нельзя менять идентификатор аккаунта. Импортируйте копию без смены владельца." }
        if (!adopt) return applyRemote(contents.snapshot)

        val oldId = profile.id
        var previous: Snapshot? = null
        // All Room mutations are transactional, including the merge.
        val summary = db.withTransaction {
            previous = buildSnapshot()
            reassignIdentityInDb(oldId, contents.ownerId, contents.ownerName)
            val local = buildSnapshot()
            val merged = SyncMerge.merge(local, contents.snapshot)
            write(merged)
            summarize(local, merged)
        }
        // Publish identity after the Room commit, using synchronous persistence.
        // If SharedPreferences refuses to persist, restore the pre-adoption DB.
        try {
            profile.adopt(contents.ownerId, contents.ownerName)
        } catch (failure: Exception) {
            db.withTransaction { write(requireNotNull(previous)) }
            throw failure
        }
        refreshWidget()
        return summary
    }

    /** Must be called within the caller's Room transaction. */
    private suspend fun reassignIdentityInDb(temporary: String, newId: String, name: String) {
        dao.deleteUser(temporary)
        dao.upsertUser(AppUser(newId, name, com.mok.buylist.sync.MutationClock.next()))
        dao.reassignItems(temporary, newId)
        for (item in dao.getAllItems()) {
            val event = reassignPurchaseEvent(item.purchaseEvent, temporary, newId)
            if (event != item.purchaseEvent) dao.updateItem(item.copy(purchaseEvent = event))
        }
        for (list in dao.getArchives()) {
            val replaced = list.buyerIds.map { if (it == temporary) newId else it }
            val events = list.events.map { reassignPurchaseEvent(it, temporary, newId) }
            if (temporary in list.buyerIds || events != list.events)
                dao.updateArchived(list.copy(buyers = replaced.joinToString("\n"),
                    purchaseEvents = events.joinToString("\n")))
        }
    }

    private fun summarize(local: Snapshot, merged: Snapshot): SyncSummary {
        val localItems = local.items.associateBy { it.key }
        val localArchives = local.archives.mapTo(HashSet()) { it.uid }
        return SyncSummary(
            items = merged.items.count { localItems[it.key] != it } + local.items.count { old -> merged.items.none { it.key == old.key } },
            archives = merged.archives.count { it.uid !in localArchives },
        )
    }

    /** Вызывать внутри транзакции: приводит таблицы к слитому состоянию, сохраняя локальные id. */
    /** Materialize the exact already-merged state without churning unchanged rows.
     * Deletions here are differences against the authoritative merged result,
     * not against a partial network response.
     */
    private suspend fun writeCatalog(merged: Snapshot, baseline: Snapshot? = null) {
        val previous = baseline ?: buildCatalogSnapshot()
        val lenta = snapshotRowDelta(previous.products, merged.products) { it.id }
        val codes = snapshotRowDelta(previous.productBarcodes, merged.productBarcodes) { it.productId to it.code }
        val custom = snapshotRowDelta(previous.customProducts, merged.customProducts) { it.id }
        val stores = snapshotRowDelta(previous.stores, merged.stores) { it.id }
        val ownCodes = snapshotRowDelta(previous.customProductBarcodes, merged.customProductBarcodes) { it.productId to it.code }
        val links = snapshotRowDelta(previous.storeProducts, merged.storeProducts) { it.storeId to it.productKey }

        dao.deleteStoreProductRows(links.removed)
        dao.deleteCatalogBarcodeRows(codes.removed)
        dao.deleteCustomBarcodeRows(ownCodes.removed)
        dao.deleteCatalogProductRows(lenta.removed)
        dao.deleteCustomProductRows(custom.removed)
        dao.deleteStoreRows(stores.removed)
        dao.upsertLentaProducts(lenta.changed)
        dao.upsertCustomProducts(custom.changed)
        dao.upsertStores(stores.changed)
        dao.replaceCatalogBarcodeRows(codes.changed)
        dao.upsertCustomProductBarcodes(ownCodes.changed)
        dao.upsertStoreProducts(links.changed)
    }

    private suspend fun write(merged: Snapshot, includeCatalog: Boolean = true) {
        val receipts = snapshotRowDelta(dao.getReceipts(), merged.receipts) { it.key }
        val links = snapshotRowDelta(dao.getReceiptLinks(), merged.receiptLinks) { it.receiptKey to it.lineIndex }
        dao.deleteReceiptLinkRows(links.removed)
        dao.deleteReceiptRows(receipts.removed)
        dao.upsertReceipts(receipts.changed)
        dao.upsertReceiptLinks(links.changed)
        if (includeCatalog) writeCatalog(merged)

        val users = snapshotRowDelta(dao.getUsers(), merged.users.map { AppUser(it.id, it.name, it.at) }) { it.id }
        dao.deleteUserRows(users.removed)
        dao.insertUsers(users.changed)

        val existing = dao.getAllItems().associateBy { it.nameKey }
        val mergedKeys = HashSet<String>()
        for (item in merged.items) {
            mergedKeys += item.key
            val old = existing[item.key]
            val row = ShoppingItem(
                id = old?.id ?: UUID.randomUUID().toString(),
                name = item.name,
                nameKey = item.key,
                createdAt = item.createdAt,
                updatedAt = item.at,
                deleted = item.bought,
                authorId = item.author,
                quantity = item.quantity,
                purchaseEvent = item.purchaseEvent,
                productId = item.productId,
                weightGrams = item.weightGrams,
                customProductId = item.customProductId,
                plannedStoreId = item.plannedStoreId,
                plannedStoreAt = item.plannedStoreAt,
                plannedPriceKopecks = item.plannedPriceKopecks,
                plannedPriceStoreId = item.plannedPriceStoreId,
            )
            when {
                old == null -> dao.insertItem(row)
                old != row -> dao.updateItem(row)
            }
        }
        existing.values.filter { it.nameKey !in mergedKeys }.map { it.id }.chunked(400).forEach { dao.deleteItemsByIds(it) }

        val localArchives = dao.getArchives().associateBy { it.uid }
        val mergedUids = HashSet<String>()
        for (archive in merged.archives) {
            mergedUids += archive.uid
            val old = localArchives[archive.uid]
            val row = ArchivedList(
                id = old?.id ?: 0,
                completedAt = archive.completedAt,
                itemCount = archive.names.size,
                items = archive.names.joinToString("\n"),
                tripMillis = archive.tripMillis,
                visits = archive.visits,
                uid = archive.uid,
                buyers = archive.buyers.joinToString("\n"),
                quantities = archive.quantities.joinToString("\n"),
                purchaseEvents = archive.purchaseEvents.joinToString("\n"),
                remainingEvents = archive.remainingEvents,
            )
            val id = when {
                old == null -> dao.insertArchived(row)
                else -> {
                    if (old != row) dao.updateArchived(row)
                    old.id
                }
            }
        }
        for (old in localArchives.values) {
            if (old.uid in mergedUids) continue
            dao.deleteArchived(old.id)
        }

        // Preserve deletion markers for arbitrarily long offline periods.
        val tombstones = snapshotRowDelta(dao.getTombstones().filter { includeCatalog || it.kind != TombKind.PRODUCT.code },
            merged.tombs.filter { includeCatalog || it.kind != TombKind.PRODUCT }
                .map { Tombstone(it.kind.code, it.key, it.at) }) { it.kind to it.target }
        dao.deleteTombstoneRows(tombstones.removed)
        dao.upsertTombstones(tombstones.changed)
    }

    internal suspend fun refreshWidget() = ShoppingWidget().updateAll(context)

    private companion object {
        const val MAX_NAME_LENGTH = 30
        const val MAX_CUSTOM_PRODUCT_NAME_LENGTH = 200
    }
}
