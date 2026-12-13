package com.mok.buylist.ui

import com.mok.buylist.data.CatalogBarcodeIndex
import com.mok.buylist.data.CatalogSearchQuery
import com.mok.buylist.data.CustomProduct
import com.mok.buylist.data.CustomProductBarcode
import com.mok.buylist.data.customKey

/** Local retrieval shares the same active barcode claims as receipt resolution. */
internal class LocalProductSearchIndex(
    products: List<CustomProduct>,
    barcodes: List<CustomProductBarcode>,
) {
    private val active = products.filterNot { it.deleted }
    private val index = CatalogBarcodeIndex(active, emptyList(), barcodes, emptyList())

    fun search(query: String, showAllWhenBlank: Boolean = false, minLength: Int = 1): List<CustomProduct> {
        val search = CatalogSearchQuery(query)
        if (search.text.isEmpty()) return if (showAllWhenBlank) active else emptyList()
        if (search.text.length < minLength) return emptyList()
        return active.mapNotNull { product ->
            val key = customKey(product.id)
            if (!index.matches(key, search, product.name)) null
            else product to search.rank(product.name, codes = index.codes(key))
        }.sortedBy { it.second }.map { it.first }
    }
}
