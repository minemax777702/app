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
)

internal data class CatalogAdminProduct(
    val key: String, val name: String, val pack: String, val weighted: Boolean?,
    val barcodes: Set<String>, val lockedFields: Set<String>,
)

internal fun catalogAdminProducts(snapshot: Snapshot, locked: Map<String, Set<String>>): List<CatalogAdminProduct> {
    val result = snapshot.products.map { p ->
        val key = "lenta:${p.id}"
        val claims = snapshot.productBarcodes.filter { it.productId == p.id }
        val codes = (claims.filterNot { it.deleted }.map { it.code } +
            listOf(p.ean).filter { code -> claims.none { it.code == code && it.deleted } }).filter(::validProductBarcode).toSet()
        CatalogAdminProduct(key, p.name, p.pack, p.isWeighted, codes, locked[key].orEmpty())
    } + snapshot.customProducts.filterNot { it.deleted }.map { p ->
        val key = customKey(p.id)
        val claims = snapshot.customProductBarcodes.filter { it.productId == p.id }
        val codes = (claims.filterNot { it.deleted }.map { it.code } +
            listOf(p.barcode).filter { code -> claims.none { it.code == code && it.deleted } }).filter(::validProductBarcode).toSet()
        CatalogAdminProduct(key, p.name, "", p.isWeighted, codes, locked[key].orEmpty())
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
    val products = snapshot.customProducts.filterNot { it.deleted }.groupBy {
        receiptNameKey(it.name) to it.isWeighted
    }.values.filter { it.size > 1 }.map { group ->
        CatalogDuplicateCandidate("product", group.first().name, group.map { customKey(it.id) }, group.map { it.name })
    }
    return (stores + products).sortedWith(compareBy<CatalogDuplicateCandidate> { it.kind }.thenBy { it.label })
}
