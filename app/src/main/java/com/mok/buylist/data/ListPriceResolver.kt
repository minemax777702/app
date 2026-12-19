package com.mok.buylist.data

/** Создаётся для одной транзакции. История и предложения читаются по требованию,
 * максимум один раз на всю пачку позиций. */
internal class ListPriceResolver(
    private val catalog: CatalogReadModel,
    private val address: String,
    private val outlet: String,
    private val loadOffers: suspend (String) -> List<OutletPriceObservation>,
    private val loadHistory: suspend () -> List<PurchaseEvent>,
) {
    private var offers: Map<String, List<OutletPriceObservation>>? = null
    private var purchases: Map<String, List<PurchaseEvent>>? = null

    suspend fun history(key: String): List<PurchaseEvent> {
        val grouped = purchases ?: loadHistory().groupBy {
            catalog.canonical(if (it.customProductId.isNotBlank()) customKey(it.customProductId)
                else it.productId?.let { id -> "lenta:$id" }.orEmpty())
        }.also { purchases = it }
        return grouped[catalog.canonical(key)].orEmpty()
    }

    suspend fun resolve(productKey: String, storeId: String, excludedEventId: String? = null,
        includeHistory: Boolean = true, expectedWeighted: Boolean? = null): Long? {
        if (productKey.isBlank() || storeId.isBlank()) return null
        val key = catalog.canonical(productKey)
        val store = catalog.store(storeId)
        val shop = catalog.activeStores[store]
        if (store != lentaStoreId() && shop == null) return null
        val products = catalog.productsByKey[key].orEmpty()
        val custom = catalog.customByKey[key].orEmpty()
        var weighted = expectedWeighted
        for (product in products) {
            val value = product.isWeighted ?: continue
            if (weighted != null && weighted != value) return null
            weighted = value
        }
        for (product in custom) {
            if (weighted != null && weighted != product.isWeighted) return null
            weighted = product.isWeighted
        }
        val links = catalog.memberships[key to store].orEmpty()
        val saved = savedStoreQuote(links.asSequence().filter { it.priceKopecks != null }
            .maxWithOrNull(compareBy<StoreProduct> { it.updatedAt }.thenBy { it.productKey }))
        val magnit = shop?.nameKey == nameKeyOf(MAGNIT_STORE_NAME)
        val branch = when {
            magnit && links.isNotEmpty() && outlet.isNotBlank() -> {
                val byKey = offers ?: loadOffers(outlet).groupBy { catalog.canonical(it.productKey) }
                    .also { offers = it }
                latestCompatibleOutletQuote(byKey[key].orEmpty(), "magnit", outlet, weighted)
            }
            store == lentaStoreId() -> latestLentaQuote(products, address, weighted)
            else -> null
        }
        chooseStoreQuote(magnit, saved, branch, null)?.let { return it.priceKopecks }
        if (!includeHistory) return null
        return lastStorePurchasePrice(history(key), productKey, store, catalog.aliases, excludedEventId,
            catalog.redirects, weighted)
    }
}

internal fun plannedStoreForRepeat(event: PurchaseEvent?, catalog: CatalogReadModel): String {
    if (event == null) return ""
    val store = catalog.store(event.storeId.ifBlank {
        if (event.productId != null && event.customProductId.isBlank()) lentaStoreId() else ""
    })
    return store.takeIf { it == lentaStoreId() || it in catalog.activeStores }.orEmpty()
}
