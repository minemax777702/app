package com.mok.buylist.ui

import com.mok.buylist.data.CustomProduct
import com.mok.buylist.data.CustomProductBarcode
import com.mok.buylist.data.isBarcodeSearch
import com.mok.buylist.data.matchesProductName
import com.mok.buylist.data.nameKeyOf
import com.mok.buylist.sync.barcodeSearchMatches

/** Поиск по локальному каталогу. Индекс алиасов строится один раз при изменении каталога. */
internal class LocalProductSearchIndex(
    private val products: List<CustomProduct>,
    barcodes: List<CustomProductBarcode>,
) {
    private val aliasesByProduct = barcodes.groupBy { it.productId }

    fun search(query: String, showAllWhenBlank: Boolean = false, minLength: Int = 1): List<CustomProduct> {
        val q = query.trim()
        if (q.isEmpty() || (showAllWhenBlank && nameKeyOf(q).isBlank())) {
            return if (showAllWhenBlank) products.filterNot { it.deleted } else emptyList()
        }
        if (q.length < minLength) return emptyList()
        val barcodeOnly = isBarcodeSearch(q)
        return products.filter { product ->
            if (product.deleted) return@filter false
            val aliases = aliasesByProduct[product.id].orEmpty()
            (!barcodeOnly && matchesProductName(product.name, q)) ||
                aliases.any { !it.deleted && barcodeSearchMatches(it.code, q) } ||
                (product.barcode.isNotBlank() && barcodeSearchMatches(product.barcode, q) &&
                    aliases.none { it.deleted && it.code == product.barcode })
        }
    }
}
