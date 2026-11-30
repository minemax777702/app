package com.mok.buylist.data

import com.mok.buylist.sync.barcodeMatches
import com.mok.buylist.sync.barcodeSearchMatches

/** Barcode ownership belongs to an active product, never to a store. */
internal class CatalogBarcodeIndex(
    custom: List<CustomProduct>,
    lenta: List<LentaProduct>,
    customBarcodes: List<CustomProductBarcode>,
    lentaBarcodes: List<StoredProductBarcode>,
) {
    private val codesByKey: Map<String, Set<String>> = buildMap {
        val customRows = customBarcodes.groupBy { it.productId }
        val lentaRows = lentaBarcodes.groupBy { it.productId }
        custom.filterNot { it.deleted }.forEach { product ->
            val rows = customRows[product.id].orEmpty()
            put(customKey(product.id), buildSet {
                rows.filterNot { it.deleted }.forEach { add(it.code) }
                if (rows.none { it.deleted && it.code == product.barcode }) add(product.barcode)
            }.filter(::validProductBarcode).toSet())
        }
        lenta.forEach { product ->
            val rows = lentaRows[product.id].orEmpty()
            put("lenta:${product.id}", buildSet {
                rows.filterNot { it.deleted }.forEach { add(it.code) }
                if (rows.none { it.deleted && it.code == product.ean }) add(product.ean)
            }.filter(::validProductBarcode).toSet())
        }
    }

    fun exact(code: String): List<String> = if (!validProductBarcode(code)) emptyList()
        else codesByKey.filterValues { codes -> codes.any { barcodeMatches(it, code) } }.keys.sorted()

    fun searchMatches(productKey: String, query: String): Boolean =
        query.isNotBlank() && codesByKey[productKey].orEmpty().any { barcodeSearchMatches(it, query) }
}

/** Reuse one confirmed identity; never choose randomly among conflicting products. */
internal fun uniqueBarcodeProductKey(matches: List<String>, identities: Map<String, String>): String? {
    val canonical = matches.map { identities[it] ?: it }.distinct()
    return canonical.singleOrNull()
}
