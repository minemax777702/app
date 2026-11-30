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

    fun merge(first: Snapshot, second: Snapshot): Snapshot =
        SyncMerge.merge(only(first), only(second))

    /** Keep prices for the current local Lenta address, never copy another user's. */
    fun withLocalPrices(shared: Snapshot, local: Snapshot): Snapshot {
        val known = local.products.associateBy { it.id }
        return only(shared).let { catalog ->
            catalog.copy(products = catalog.products.map { product ->
                val old = known[product.id] ?: return@map product
                product.copy(priceKopecks = old.priceKopecks, priceType = old.priceType,
                    address = old.address, storeId = old.storeId, channel = old.channel,
                    fetchedAt = old.fetchedAt)
            })
        }
    }
}
