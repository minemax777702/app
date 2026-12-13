package com.mok.buylist.sync

/**
 * Explicit allowlist for the shared product directory. Never send a complete
 * list snapshot to the shared endpoint: it may contain private receipts,
 * purchases, authors, archives and account-specific Lenta addresses.
 */
internal object SharedCatalog {
    fun only(source: Snapshot): Snapshot = Snapshot(
        products = source.products.map { product ->
            product.copy(priceKopecks = null, priceType = "", address = "", storeId = 0L,
                channel = "lo", fetchedAt = 0L)
        },
        productBarcodes = source.productBarcodes,
        customProducts = source.customProducts,
        stores = source.stores,
        customProductBarcodes = source.customProductBarcodes,
        storeProducts = source.storeProducts,
        tombs = source.tombs.filter { it.kind == TombKind.PRODUCT },
    )

    /** List-owned data only. Product deletion/redirect markers belong to the
     * account catalog, not to the list. All fiscal records remain untouched. */
    fun listOnly(source: Snapshot): Snapshot = source.copy(
        products = emptyList(), productBarcodes = emptyList(), customProducts = emptyList(),
        stores = emptyList(), customProductBarcodes = emptyList(), storeProducts = emptyList(),
        tombs = source.tombs.filterNot { it.kind == TombKind.PRODUCT },
    )

    /** Compatibility normalization for old snapshots and local observation. */
    fun withoutOutletPrices(source: Snapshot): Snapshot = source.copy(products = only(source).products)

    fun merge(first: Snapshot, second: Snapshot): Snapshot =
        sanitizeLegacyResidue(SyncMerge.merge(only(first), only(second)))

    /**
     * A supplier template with an invalid check digit is not a confirmed barcode.
     * Remove stale no-price associations only when a product deletion is known.
     * Preserve priced links and unknown orphan identities for explicit review.
     * Keep this separate from only(): the incoming wire snapshot must remain exact.
     */
    fun sanitizeLegacyResidue(source: Snapshot): Snapshot {
        val deletedLenta = source.tombs.filter { it.kind == TombKind.PRODUCT }
            .associate { it.key to it.at }
        val present = source.products.mapTo(HashSet()) { it.id.toString() }
        return source.copy(
            products = source.products.map { product ->
                if (product.ean.isNotBlank() && !com.mok.buylist.data.validProductBarcode(product.ean))
                    product.copy(ean = "") else product
            },
            productBarcodes = source.productBarcodes.filter { com.mok.buylist.data.validProductBarcode(it.code) },
            storeProducts = source.storeProducts.filterNot { link ->
                val id = link.productKey.removePrefix("lenta:")
                link.productKey.startsWith("lenta:") && id !in present &&
                    link.priceKopecks == null && (deletedLenta[id] ?: Long.MIN_VALUE) >= link.updatedAt
            },
        )
    }

    /** Keep prices for the current local Lenta address, never copy another user's. */
    fun withLocalPrices(shared: Snapshot, local: Snapshot): Snapshot {
        val known = local.products.associateBy { it.id }
        return only(shared).let { catalog ->
            catalog.copy(products = catalog.products.map { product ->
                val old = known[product.id] ?: return@map product
                if (old.isWeighted != product.isWeighted) return@map product
                product.copy(priceKopecks = old.priceKopecks, priceType = old.priceType,
                    address = old.address, storeId = old.storeId, channel = old.channel,
                    fetchedAt = old.fetchedAt)
            })
        }
    }
}
