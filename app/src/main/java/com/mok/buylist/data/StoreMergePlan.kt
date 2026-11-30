package com.mok.buylist.data

import com.mok.buylist.sync.Snapshot

internal data class StoreMergePlan(val snapshot: Snapshot, val movedProducts: Int, val conflictNames: List<String>)

/** Preserve historical IDs and receipts. Only live assortment and explicit prices move. */
internal fun planStoreMerge(snapshot: Snapshot, sourceId: String, targetId: String, at: Long): StoreMergePlan {
    require(sourceId != targetId && sourceId != lentaStoreId() && targetId != lentaStoreId()) { "Выберите два обычных магазина" }
    val source = snapshot.stores.singleOrNull { it.id == sourceId && !it.deleted }
        ?: error("Исходный магазин не найден")
    require(snapshot.stores.any { it.id == targetId && !it.deleted }) { "Магазин назначения не найден" }
    val identities = sharedCatalogIdentities(snapshot.products.map { it.toProduct() }, snapshot.customProducts,
        snapshot.productBarcodes, snapshot.customProductBarcodes, catalogRedirects(snapshot.tombs))
    fun key(link: StoreProduct) = identities[link.productKey] ?: link.productKey
    val sourceGroups = snapshot.storeProducts.filter { it.storeId == sourceId && !it.deleted }.groupBy(::key)
    val targetGroups = snapshot.storeProducts.filter { it.storeId == targetId && !it.deleted }.groupBy(::key)
    val conflicts = sourceGroups.mapNotNull { (product, links) ->
        val prices = (links + targetGroups[product].orEmpty()).mapNotNull { it.priceKopecks }.distinct()
        if (prices.size > 1) {
            snapshot.customProducts.firstOrNull { customKey(it.id) == product }?.name
                ?: snapshot.products.firstOrNull { "lenta:${it.id}" == product }?.name ?: product
        } else null
    }.distinct().sorted()
    if (conflicts.isNotEmpty()) return StoreMergePlan(snapshot, sourceGroups.size, conflicts)
    val rows = snapshot.storeProducts.associateBy { it.storeId to it.productKey }.toMutableMap()
    val stamp = maxOf(at, source.updatedAt + 1,
        (snapshot.storeProducts.filter { it.storeId == sourceId || it.storeId == targetId }.maxOfOrNull { it.updatedAt } ?: 0L) + 1)
    for ((product, links) in sourceGroups) {
        val existing = targetGroups[product].orEmpty()
        val price = (links + existing).mapNotNull { it.priceKopecks }.firstOrNull()
        val targetKeys = existing.map { it.productKey }.ifEmpty { listOf(product) }
        targetKeys.forEach { k ->
            rows[targetId to k] = StoreProduct(targetId, k, price, stamp, false)
        }
        links.forEach { row -> rows[sourceId to row.productKey] = row.copy(deleted = true, updatedAt = stamp) }
    }
    return StoreMergePlan(enforceCatalogRedirects(snapshot.copy(
        stores = snapshot.stores.map { if (it.id == sourceId) it.copy(deleted = true, updatedAt = stamp) else it },
        storeProducts = rows.values.sortedWith(compareBy<StoreProduct> { it.storeId }.thenBy { it.productKey }),
        tombs = snapshot.tombs + catalogRedirect("store:$sourceId", "store:$targetId", stamp),
    )), sourceGroups.size, emptyList())
}
