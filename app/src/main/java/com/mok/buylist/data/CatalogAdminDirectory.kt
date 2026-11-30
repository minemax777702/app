package com.mok.buylist.data

import com.mok.buylist.sync.Snapshot

internal data class StoreAliasEntry(val key: String, val storeId: String, val deleted: Boolean, val updatedAt: String)
internal data class CatalogDuplicateCandidate(val kind: String, val label: String, val keys: List<String>, val names: List<String>)
internal data class CatalogAdminDirectory(
    val stores: List<ShoppingStore>,
    val aliases: List<StoreAliasEntry>,
    val duplicates: List<CatalogDuplicateCandidate>,
)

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
