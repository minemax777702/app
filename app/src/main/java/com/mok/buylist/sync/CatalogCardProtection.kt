package com.mok.buylist.sync

import com.mok.buylist.data.customKey

/** Only administrator-confirmed fields are authoritative. Prices and the rest of the
 * card retain ordinary conflict resolution. The reference is the verified server row. */
internal class CatalogCardProtection(
    private val authoritative: Snapshot = Snapshot(),
    val fields: Map<String, Set<String>> = emptyMap(),
) {
    fun apply(candidate: Snapshot): Snapshot {
        if (fields.isEmpty()) return candidate
        val lenta = authoritative.products.associateBy { it.id }
        val custom = authoritative.customProducts.associateBy { it.id }
        val lockedLenta = fields.filterValues { "barcodes" in it }.keys
            .filter { it.startsWith("lenta:") }.mapNotNull { it.removePrefix("lenta:").toLongOrNull() }.toSet()
        val lockedCustom = fields.filterValues { "barcodes" in it }.keys
            .filter { it.startsWith("custom:") }.map { it.removePrefix("custom:") }.toSet()
        return candidate.copy(
            products = candidate.products.map { product ->
                val locked = fields["lenta:${product.id}"].orEmpty()
                val server = lenta[product.id] ?: return@map product
                product.copy(
                    name = if ("name" in locked) server.name else product.name,
                    pack = if ("pack" in locked) server.pack else product.pack,
                    isWeighted = if ("weighted" in locked) server.isWeighted else product.isWeighted,
                    ean = if ("barcodes" in locked) server.ean else product.ean,
                )
            },
            customProducts = candidate.customProducts.map { product ->
                val locked = fields[customKey(product.id)].orEmpty()
                val server = custom[product.id] ?: return@map product
                product.copy(
                    name = if ("name" in locked) server.name else product.name,
                    isWeighted = if ("weighted" in locked) server.isWeighted else product.isWeighted,
                    barcode = if ("barcodes" in locked) server.barcode else product.barcode,
                )
            },
            productBarcodes = (candidate.productBarcodes.filterNot { it.productId in lockedLenta } +
                authoritative.productBarcodes.filter { it.productId in lockedLenta && candidate.products.any { p -> p.id == it.productId } })
                .sortedWith(compareBy<com.mok.buylist.data.StoredProductBarcode> { it.productId }.thenBy { it.code }),
            customProductBarcodes = (candidate.customProductBarcodes.filterNot { it.productId in lockedCustom } +
                authoritative.customProductBarcodes.filter { it.productId in lockedCustom && candidate.customProducts.any { p -> p.id == it.productId && !p.deleted } })
                .sortedWith(compareBy<com.mok.buylist.data.CustomProductBarcode> { it.productId }.thenBy { it.code }),
        )
    }
}
