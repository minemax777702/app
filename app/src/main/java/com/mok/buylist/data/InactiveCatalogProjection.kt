package com.mok.buylist.data

import com.mok.buylist.sync.SharedCatalog
import com.mok.buylist.sync.Snapshot

/**
 * A cold workspace is a recoverable projection of the durable account catalog,
 * not another authority. Preserve all list-referenced cards, their aliases,
 * local provider context, outlet evidence references, stores and tombstones.
 * A missing or newer local row that is not covered by the committed account
 * state prevents compaction. No list, receipt or purchase data is modified.
 */
internal fun inactiveCatalogProjection(
    source: Snapshot,
    durable: Snapshot,
    observations: List<OutletPriceObservation>,
): Snapshot? {
    val canonical = SharedCatalog.merge(durable, durable)
    if (SharedCatalog.merge(canonical, source) != canonical) return null

    val inventory = catalogUuidInventory(SharedCatalog.listOnly(source), observations)
    // An unrecognized historical format cannot prove which cards it needs.
    if (inventory.unresolvedReferences.any {
            it.endsWith(":unreadable-event") || it.endsWith(":unknown-format")
        }) return null

    val required = inventory.ids.keys.toMutableSet()
    // The local price/address fields are deliberately excluded from the account
    // metadata. Keep their cards until provider context has its own read store.
    for (product in source.products) {
        if (product.priceKopecks != null || product.address.isNotBlank() ||
            product.storeId != 0L || product.fetchedAt != 0L) {
            required.add("lenta:${product.id}")
        }
    }
    // Historical product redirects still need their target cards.
    val redirects = catalogRedirects(source.tombs)
    for (key in required.toList()) {
        redirects[key]?.let(required::add)
    }

    val catalog = SharedCatalog.only(source)
    return catalog.copy(
        products = source.products.filter { "lenta:${it.id}" in required },
        productBarcodes = source.productBarcodes.filter { "lenta:${it.productId}" in required },
        customProducts = source.customProducts.filter { customKey(it.id) in required },
        customProductBarcodes = source.customProductBarcodes.filter { customKey(it.productId) in required },
        storeProducts = source.storeProducts.filter { it.productKey in required },
    )
}
