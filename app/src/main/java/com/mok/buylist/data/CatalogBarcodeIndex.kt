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
                addAll(activeCatalogCodes(product.barcode, rows.map { CatalogCodeClaim(it.code, it.updatedAt, it.deleted) }))
            })
        }
        lenta.forEach { product ->
            val rows = lentaRows[product.id].orEmpty()
            put("lenta:${product.id}", buildSet {
                addAll(activeCatalogCodes(product.ean, rows.map { CatalogCodeClaim(it.code, it.updatedAt, it.deleted) }))
            })
        }
    }

    fun codes(productKey: String): Set<String> = codesByKey[productKey].orEmpty()

    fun exact(code: String): List<String> = if (!validProductBarcode(code)) emptyList()
        else codesByKey.filterValues { codes -> codes.any { barcodeMatches(it, code) } }.keys.sorted()

    fun matches(productKey: String, query: CatalogSearchQuery, name: String, pack: String = ""): Boolean =
        query.matches(name, pack, codes(productKey))

    fun searchMatches(productKey: String, query: String): Boolean =
        query.isNotBlank() && codesByKey[productKey].orEmpty().any { barcodeSearchMatches(it, query) }
}

/** Reuse one confirmed identity; never choose randomly among conflicting products. */
internal fun uniqueBarcodeProductKey(matches: List<String>, identities: Map<String, String>): String? {
    val canonical = matches.map { identities[it] ?: it }.distinct()
    return canonical.singleOrNull()
}

/** Canonicalize equivalent GTIN representations for tombstones and ownership.
 * Keep original visible code strings; the latest explicit claim wins.
 * At identical revisions deletion wins. A primary field alone cannot undo a tombstone.
 */
internal data class CatalogCodeClaim(val code: String, val updatedAt: Long, val deleted: Boolean)

internal fun activeCatalogCodes(primary: String, claims: List<CatalogCodeClaim>): Set<String> {
    fun canonical(raw: String): String? = raw.trim().takeIf(::validProductBarcode)?.padStart(14, '0')
    val revisions = claims.mapNotNull { claim -> canonical(claim.code)?.let { it to claim } }
        .groupBy({ it.first }, { it.second })
        .mapValues { (_, rows) -> rows.maxWith(compareBy<CatalogCodeClaim> { it.updatedAt }.thenBy { it.deleted }.thenBy { it.code }) }
    return buildSet {
        revisions.values.filterNot { it.deleted }.forEach { add(it.code.trim()) }
        canonical(primary)?.let { key -> if (key !in revisions) add(primary.trim()) }
    }
}
