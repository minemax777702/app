package com.mok.buylist.data

import com.mok.buylist.sync.Snapshot
import com.mok.buylist.sync.barcodeMatches

internal data class ProductMergePlan(val snapshot: Snapshot, val movedProducts: Int, val movedBarcodes: Int, val conflictNames: List<String>)

/** Own catalog only; external catalog identities must not be arbitrarily merged. */
internal fun planProductMerge(snapshot: Snapshot, sourceKey: String, targetKey: String, at: Long): ProductMergePlan {
    require(sourceKey.startsWith("custom:") && targetKey.startsWith("custom:") && sourceKey != targetKey)
    val source = snapshot.customProducts.singleOrNull { customKey(it.id) == sourceKey && !it.deleted }
        ?: error("Исходный товар не найден")
    val target = snapshot.customProducts.singleOrNull { customKey(it.id) == targetKey && !it.deleted }
        ?: error("Основной товар не найден")
    fun codes(product: CustomProduct): Set<String> {
        val rows = snapshot.customProductBarcodes.filter { it.productId == product.id }
        return (rows.filterNot { it.deleted }.map { it.code } +
            listOf(product.barcode).filter { code -> rows.none { it.code == code && it.deleted } })
            .filter(::validProductBarcode).toSet()
    }
    val a = codes(source); val b = codes(target)
    val allCodes = a + b
    val index = CatalogBarcodeIndex(snapshot.customProducts, snapshot.products.map { it.toProduct() },
        snapshot.customProductBarcodes, snapshot.productBarcodes)
    val conflicts = mutableListOf<String>()
    if (source.isWeighted != target.isWeighted) conflicts += "Разные единицы продажи"
    if (a.isNotEmpty() && b.isNotEmpty() && a.none { code -> b.any { barcodeMatches(code, it) } })
        conflicts += "Разные подтверждённые штрихкоды"
    if (allCodes.any { code -> index.exact(code).any { it != sourceKey && it != targetKey } })
        conflicts += "Штрихкод связан с третьим товаром"
    if (source.estimatedPriceKopecks != null && target.estimatedPriceKopecks != null &&
        source.estimatedPriceKopecks != target.estimatedPriceKopecks) conflicts += "Разные базовые цены"
    val activeStores = snapshot.stores.filterNot { it.deleted }.mapTo(HashSet()) { it.id } + lentaStoreId()
    val from = snapshot.storeProducts.filter { it.productKey == sourceKey && !it.deleted && it.storeId in activeStores }
    val to = snapshot.storeProducts.filter { it.productKey == targetKey && !it.deleted }.associateBy { it.storeId }
    from.forEach { link ->
        val other = to[link.storeId]?.priceKopecks
        if (link.priceKopecks != null && other != null && link.priceKopecks != other)
            conflicts += "Разные цены: " + (snapshot.stores.firstOrNull { it.id == link.storeId }?.name ?: link.storeId)
    }
    if (conflicts.isNotEmpty()) return ProductMergePlan(snapshot, from.size, (a-b).size, conflicts.distinct())
    val stamp = maxOf(at, source.updatedAt + 1, target.updatedAt + 1,
        (snapshot.customProductBarcodes.maxOfOrNull { it.updatedAt } ?: 0L) + 1,
        (snapshot.storeProducts.maxOfOrNull { it.updatedAt } ?: 0L) + 1)
    val aliases = snapshot.customProductBarcodes.associateBy { it.productId to it.code }.toMutableMap()
    allCodes.forEach { code ->
        aliases[target.id to code] = CustomProductBarcode(target.id, code, stamp)
    }
    val links = snapshot.storeProducts.associateBy { it.storeId to it.productKey }.toMutableMap()
    from.forEach { link ->
        links[link.storeId to targetKey] = StoreProduct(link.storeId, targetKey, to[link.storeId]?.priceKopecks ?: link.priceKopecks, stamp)
    }
    val result = snapshot.copy(
        customProducts = snapshot.customProducts.map {
            if (it.id == source.id) it.copy(deleted = true, updatedAt = stamp)
            else if (it.id == target.id) it.copy(barcode = it.barcode.takeIf { code -> code in allCodes } ?: allCodes.sorted().firstOrNull().orEmpty(),
                estimatedPriceKopecks = it.estimatedPriceKopecks ?: source.estimatedPriceKopecks, updatedAt = stamp)
            else it
        },
        customProductBarcodes = aliases.values.sortedWith(compareBy<CustomProductBarcode> { it.productId }.thenBy { it.code }),
        storeProducts = links.values.sortedWith(compareBy<StoreProduct> { it.storeId }.thenBy { it.productKey }),
        tombs = snapshot.tombs + catalogRedirect(sourceKey, targetKey, stamp),
    )
    return ProductMergePlan(enforceCatalogRedirects(result), from.size, (a-b).size, emptyList())
}
