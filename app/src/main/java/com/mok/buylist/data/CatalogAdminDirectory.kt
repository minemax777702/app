package com.mok.buylist.data

import com.mok.buylist.sync.Snapshot

internal data class StoreAliasEntry(val key: String, val storeId: String, val deleted: Boolean, val updatedAt: String)
internal data class CatalogDuplicateCandidate(val kind: String, val label: String, val keys: List<String>, val names: List<String>)
internal data class CatalogAdminDirectory(
    val stores: List<ShoppingStore>,
    val aliases: List<StoreAliasEntry>,
    val duplicates: List<CatalogDuplicateCandidate>,
    val products: List<CatalogAdminProduct> = emptyList(),
    val revision: Long = -1,
    val verifiedProductMerges: List<Pair<String, String>> = emptyList(),
)

internal data class CatalogAdminProduct(
    val key: String, val name: String, val pack: String, val weighted: Boolean?,
    val barcodes: Set<String>, val lockedFields: Set<String>,
    val imageUrl: String = "",
    val magnitArticle: String? = null,
    val priceKopecks: Long? = null,
    val storeNames: List<String> = emptyList(),
)

internal fun adminFamilyRepresentative(products: List<CatalogAdminProduct>): CatalogAdminProduct? =
    products.minWithOrNull(compareBy<CatalogAdminProduct> { it.priceKopecks == null }
        .thenBy { it.priceKopecks ?: Long.MAX_VALUE }.thenBy { it.key })

internal fun catalogAdminProducts(
    snapshot: Snapshot,
    locked: Map<String, Set<String>>,
    local: Snapshot = Snapshot(),
    address: String = "",
    magnitOffers: List<OutletPriceObservation> = emptyList(),
): List<CatalogAdminProduct> {
    val redirects = catalogRedirects(snapshot.tombs)
    val stores = snapshot.stores.filterNot { it.deleted }.associate { it.id to it.name } + (lentaStoreId() to "Лента")
    val identities = sharedCatalogIdentities(snapshot.products.map { it.toProduct() }, snapshot.customProducts,
        snapshot.productBarcodes, snapshot.customProductBarcodes, redirects)
    fun canonical(key: String) = identities[key] ?: key
    fun canonicalStore(id: String) = redirects["store:$id"]?.removePrefix("store:") ?: id
    val links = snapshot.storeProducts.filter { !it.deleted && it.storeId in stores }
        .groupBy { canonical(it.productKey) }
    val localOffers = local.products.filter {
        address.isNotBlank() && it.address == address && it.channel == "locc"
    }.associateBy { it.id }
    val offers = snapshot.products.mapNotNull { product ->
        val cached = localOffers[product.id] ?: return@mapNotNull null
        if (cached.isWeighted != product.isWeighted) return@mapNotNull null
        val price = parsePriceKopecks(cached.toProduct().price)?.takeIf { it >= 0L } ?: return@mapNotNull null
        canonical("lenta:${product.id}") to price
    }.toMap()
    val magnitByKey = magnitOffers.filter { it.provider == "magnit" }.groupBy { canonical(it.productKey) }
        .mapValues { (_, rows) -> rows.maxBy { it.observedAt } }
    val events = (local.items.filter { it.bought }.map { it.purchaseEvent } +
        local.archives.flatMap { it.purchaseEvents }).mapNotNull(::decodePurchaseEvent)
    val purchases = events.mapNotNull { event ->
        val key = when {
            event.customProductId.isNotBlank() -> customKey(event.customProductId)
            event.productId != null -> "lenta:${event.productId}"
            else -> return@mapNotNull null
        }
        val store = canonicalStore(event.storeId.ifBlank {
            if (event.productId != null && event.customProductId.isBlank()) lentaStoreId() else ""
        })
        if (store !in stores || event.unitPrice == null || event.unitPrice < 0L) return@mapNotNull null
        Triple(canonical(key), store, event)
    }.groupBy { it.first }
    fun history(key: String, weighted: Boolean?) = purchases[canonical(key)].orEmpty()
        .filter { weighted == null || (it.third.weightGrams != null) == weighted }
        .groupBy { it.second }.mapValues { (_, rows) ->
            rows.maxWith(compareBy<Triple<String, String, PurchaseEvent>> { it.third.boughtAt }
                .thenBy { it.third.revisedAt }.thenBy { it.third.id }).third.unitPrice
        }
    fun prices(key: String, weighted: Boolean?): Long? {
        val linked = links[canonical(key)].orEmpty().groupBy { it.storeId }.mapValues { (_, rows) ->
            rows.maxWith(compareBy<StoreProduct> { it.updatedAt }.thenBy { it.productKey }).priceKopecks
        }
        val paid = history(key, weighted)
        val offer = offers[canonical(key)]
        val storeIds = linked.keys + paid.keys + if (offer != null) setOf(lentaStoreId()) else emptySet()
        return storeIds.mapNotNull { store ->
            val magnit = magnitByKey[canonical(key)]?.takeIf { weighted == null || it.weighted == weighted }
                ?.takeIf { stores[store]?.let(::nameKeyOf) == nameKeyOf("Магнит") && store in linked }
            magnit?.priceKopecks ?: linked[store]?.takeIf { it >= 0L } ?: offer.takeIf { store == lentaStoreId() } ?: paid[store]
        }.minOrNull()
    }
    fun names(key: String, weighted: Boolean?) =
        (links[canonical(key)].orEmpty().map { it.storeId } + history(key, weighted).keys +
            if (offers.containsKey(canonical(key))) listOf(lentaStoreId()) else emptyList())
            .mapNotNull(stores::get).distinct().sorted()
    val result = snapshot.products.map { p ->
        val key = "lenta:${p.id}"
        val claims = snapshot.productBarcodes.filter { it.productId == p.id }
        val codes = (claims.filterNot { it.deleted }.map { it.code } +
            listOf(p.ean).filter { code -> claims.none { it.code == code && it.deleted } }).filter(::validProductBarcode).toSet()
        CatalogAdminProduct(key, p.name, p.pack, p.isWeighted, codes, locked[key].orEmpty(),
            imageUrl = p.image, priceKopecks = prices(key, p.isWeighted), storeNames = (names(key, p.isWeighted) + "Лента").distinct())
    } + snapshot.customProducts.filterNot { it.deleted }.map { p ->
        val key = customKey(p.id)
        val claims = snapshot.customProductBarcodes.filter { it.productId == p.id }
        val codes = (claims.filterNot { it.deleted }.map { it.code } +
            listOf(p.barcode).filter { code -> claims.none { it.code == code && it.deleted } }).filter(::validProductBarcode).toSet()
        CatalogAdminProduct(key, p.name, "", p.isWeighted, codes, locked[key].orEmpty(),
            magnitArticle = magnitArticleForProduct(key, redirects),
            priceKopecks = prices(key, p.isWeighted) ?: p.estimatedPriceKopecks?.takeIf { it >= 0L }, storeNames = names(key, p.isWeighted))
    }
    return result.sortedWith(compareBy<CatalogAdminProduct> { nameKeyOf(it.name) }.thenBy { it.key })
}

/** Suggestions are evidence, not permission to merge: sizes and variants may differ. */
internal fun catalogDuplicateCandidates(snapshot: Snapshot): List<CatalogDuplicateCandidate> {
    val stores = snapshot.stores.filterNot { it.deleted }.groupBy {
        receiptStoreBrand(it.name)?.let(::receiptNameKey) ?: receiptNameKey(it.name)
    }.values.filter { it.size > 1 }.map { group ->
        CatalogDuplicateCandidate("store", receiptStoreBrand(group.first().name) ?: group.first().name,
            group.map { it.id }, group.map { it.name })
    }
    val activeStores = snapshot.stores.filterNot { it.deleted }.associateBy { it.id }
    val byKey = snapshot.customProducts.filterNot { it.deleted }.associateBy { customKey(it.id) }
    val products = snapshot.storeProducts.filter { !it.deleted && it.storeId in activeStores }
        .mapNotNull { link -> byKey[link.productKey]?.let { product -> link.storeId to product } }
        .groupBy { (store, product) -> Triple(store, receiptCatalogName(product.name, product.isWeighted), product.isWeighted) }
        .mapNotNull { (key, rows) ->
            val group = rows.map { it.second }.distinctBy { it.id }
            if (group.size < 2) null else CatalogDuplicateCandidate("product",
                group.first().name + " · " + activeStores.getValue(key.first).name,
                group.map { customKey(it.id) }, group.map { it.name })
        }.distinctBy { it.keys.toSet() }
    // Cross-store and receipt duplicates must be visible to the very same
    // durable merge action. Keep different/unknown units out of suggestions.
    val localRows = snapshot.customProducts.filterNot { it.deleted }.map { p ->
        Triple(customKey(p.id), p.name, p.isWeighted)
    }
    val lentaRows = snapshot.products.filter { it.isWeighted != null }.map { p ->
        Triple("lenta:${p.id}", p.name, p.isWeighted == true)
    }
    val crossStore = (localRows + lentaRows).groupBy { (_, name, weighted) ->
        weighted to receiptCatalogName(name, weighted).let { normalized ->
            if (weighted) normalized.split(' ').sorted().joinToString(" ") else normalized
        }
    }.values.mapNotNull { group ->
        if (group.size < 2 || group.count { it.first.startsWith("lenta:") } > 1 ||
            group.none { it.first.startsWith("custom:") }) return@mapNotNull null
        val ordered = group.sortedWith(compareBy<Triple<String, String, Boolean>> { it.first.startsWith("lenta:") }.thenBy { it.first })
        CatalogDuplicateCandidate("product", ordered.last().second, ordered.map { it.first }, ordered.map { it.second })
    }
    return (stores + products + crossStore).distinctBy { it.kind to it.keys.toSet() }
        .sortedWith(compareBy<CatalogDuplicateCandidate> { it.kind }.thenBy { it.label })
}

/** Only unambiguous provider and provisional receipt identities qualify for
 * automatic persistence. Ordinary similar names remain manual suggestions. */
internal fun verifiedProductMerges(snapshot: Snapshot, locked: Map<String, Set<String>> = emptyMap()): List<Pair<String, String>> {
    val redirects = catalogRedirects(snapshot.tombs)
    val products = snapshot.products.map { it.toProduct() }
    val custom = snapshot.customProducts.filterNot { it.deleted }
    val stores = standardStoreDirectory(snapshot.stores, snapshot.storeProducts)
    val identities = receiptAwareCatalogIdentities(products, custom, snapshot.productBarcodes,
        snapshot.customProductBarcodes, redirects, snapshot.storeProducts, stores)
    val byKey = custom.associateBy { customKey(it.id) }
    val lenta = products.associateBy { "lenta:${it.id}" }
    return custom.mapNotNull { source ->
        val key = customKey(source.id)
        val target = identities[key]?.takeIf { it != key } ?: return@mapNotNull null
        if (key in redirects || locked[key].orEmpty().isNotEmpty()) return@mapNotNull null
        val receipt = receiptProviderChain(source, snapshot.storeProducts, stores, snapshot.customProductBarcodes) != null
        val provider = magnitArticleForProduct(key, redirects) != null
        if (!receipt && !(provider && target.startsWith("lenta:") && source.isWeighted)) return@mapNotNull null
        val name = lenta[target]?.name ?: byKey[target]?.takeIf { magnitArticleForProduct(target, redirects) != null }?.name
            ?: return@mapNotNull null
        if (!receiptCatalogNamesMatch(source.name, name, source.isWeighted)) return@mapNotNull null
        val plan = planProductMerge(snapshot, key, target, 1)
        if (plan.conflictNames.isNotEmpty()) return@mapNotNull null
        key to target
    }.sortedWith(compareBy<Pair<String, String>> { magnitArticleForProduct(it.first, redirects) != null }.thenBy { it.first })
}
