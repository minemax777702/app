package com.mok.buylist.data

/** One identity decision policy for receipt import and normalization.
 * The provider callback only retrieves candidates; it never saves a card.
 * Its null result means an incomplete lookup, not an empty catalog.
 */
internal class CatalogResolver(
    private val local: List<ReceiptCatalogOption>,
    private val provider: (suspend (String) -> List<ReceiptCatalogOption>?)? = null,
    private val searchBarcode: Boolean = false,
) {
    private val pages = mutableMapOf<String, List<ReceiptCatalogOption>?>()

    private suspend fun search(query: String): List<ReceiptCatalogOption>? {
        if (pages.containsKey(query)) return pages[query]
        return provider?.invoke(query).also { pages[query] = it }
    }

    /** The same exact decision is used during preview and the final transaction. */
    fun resolveLocal(line: ReceiptLine): ReceiptCatalogMatch = receiptCatalogMatch(line, local)

    /** Preview only. Human review can display similar names, but never silently link them. */
    suspend fun resolve(line: ReceiptLine): ReceiptCatalogMatch {
        val known = resolveLocal(line)
        val code = line.barcode.trim().takeIf(::validProductBarcode)
        // A unique confirmed local barcode is sufficient offline. An ambiguous
        // or incompatible local claim must not be bypassed through a provider.
        if (code != null && local.any { row -> row.codes.any { com.mok.buylist.sync.barcodeMatches(it, code) } })
            return known
        if (provider == null || !shouldLookupReceiptCatalog(line, known)) {
            return if (known.options.isEmpty() && known.allowCreate) receiptCatalogReview(line, local) else known
        }
        val fetched = lookupReceiptCatalog(line, searchBarcode, ::search)
        val match = receiptCatalogReview(line, local + fetched.options)
        return if (fetched.failed) match.copy(lookupFailed = true, suggested = null, allowCreate = false) else match
    }

    /** A normalization job may save only a unique, exact official candidate
     * actually returned by the provider. A local provisional card is not evidence.
     */
    suspend fun providerMatch(line: ReceiptLine): ReceiptCatalogMatch {
        if (provider == null) return ReceiptCatalogMatch(emptyList(), lookupFailed = true, allowCreate = false)
        val fetched = lookupReceiptCatalog(line, searchBarcode, ::search)
        val exact = receiptCatalogMatch(line, fetched.options)
        val confirmed = exact.options.singleOrNull()?.takeIf {
            it.official && it.key == exact.suggested
        }
        return exact.copy(suggested = confirmed?.key?.takeUnless { fetched.failed },
            lookupFailed = fetched.failed, allowCreate = false)
    }
}
