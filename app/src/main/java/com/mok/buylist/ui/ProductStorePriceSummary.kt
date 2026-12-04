package com.mok.buylist.ui

import com.mok.buylist.data.ShoppingStore
import com.mok.buylist.data.StoreProduct

/** Сохранённая цена магазина не означает, что пользователь ввёл её вручную. */
internal enum class ProductShopPriceSource(val label: String) {
    CATALOG("Цена каталога"),
    LENTA_OVERRIDE("Ручная цена"),
    PURCHASE("Последняя покупка"),
    SAVED("Сохранённая цена"),
    UNKNOWN("Цена не указана"),
}

/** One price per store, with explicit catalog prices preferred over receipts. */
internal data class ProductShopPrice(
    val storeId: String,
    val storeName: String,
    val priceKopecks: Long?,
    val manual: Boolean = false,
    // Null means the displayed price is only a historical purchase fallback.
    val catalogPriceAt: Long? = null,
    val source: ProductShopPriceSource = ProductShopPriceSource.UNKNOWN,
)

/**
 * Use the same projection in the shopping list and product database.
 *
 * A product belongs to a store either via store_products or a confirmed
 * historical purchase. Missing prices are never treated as zero.
 * Barcode-linked catalog identities resolve to the same product.
 */
internal fun productShopPrices(
    productKey: String,
    stores: List<ShoppingStore>,
    links: List<StoreProduct>,
    purchases: List<ExpensePurchase>,
    aliases: Map<String, String> = emptyMap(),
    catalog: List<com.mok.buylist.data.LentaProduct> = emptyList(),
    address: String = "",
    magnitOffers: List<com.mok.buylist.data.OutletPriceObservation> = emptyList(),
): List<ProductShopPrice> {
    return ProductShopPriceIndex(stores, links, purchases, aliases, catalog, address, magnitOffers).prices(productKey)
}

/** Index the same price projection once per catalog snapshot, not once per product. */
internal class ProductShopPriceIndex(
    stores: List<ShoppingStore>,
    links: List<StoreProduct>,
    purchases: List<ExpensePurchase>,
    private val aliases: Map<String, String> = emptyMap(),
    catalog: List<com.mok.buylist.data.LentaProduct> = emptyList(),
    private val address: String = "",
    magnitOffers: List<com.mok.buylist.data.OutletPriceObservation> = emptyList(),
) {
    private fun canonical(key: String) = aliases[key] ?: key
    private fun canonicalStore(id: String) = aliases["store:$id"]?.removePrefix("store:") ?: id
    private val storesById = stores.distinctBy { it.id }.associateBy { it.id }
    private fun isAvailable(storeId: String) = storesById[storeId]?.deleted != true
    private val linksByKey = links.asSequence().filter { !it.deleted && isAvailable(it.storeId) }.groupBy { canonical(it.productKey) }
    private val purchasesByKey = purchases.asSequence()
        .filter { it.storeId.isNotBlank() && isAvailable(canonicalStore(it.storeId)) }.groupBy { canonical(it.productKey) }
    private val lentaByKey = catalog.distinctBy { canonical("lenta:${it.id}") }.associateBy { canonical("lenta:${it.id}") }
    private val magnitByKey = magnitOffers.filter { it.provider == "magnit" }.groupBy { canonical(it.productKey) }
        .mapValues { (_, rows) -> rows.maxBy { it.observedAt } }

    fun prices(productKey: String, preferredStoreId: String? = null): List<ProductShopPrice> {
        val key = canonical(productKey)
        val linked = linksByKey[key].orEmpty().groupBy { it.storeId }
            .mapValues { (_, rows) -> rows.maxWith(compareBy<StoreProduct> { it.updatedAt }.thenBy { it.productKey }) }
        val paid = purchasesByKey[key].orEmpty().groupBy { canonicalStore(it.storeId) }
            .mapValues { (_, rows) ->
                rows.filter { it.unitPrice != null }
                    .maxWithOrNull(compareBy<ExpensePurchase> { it.at }.thenBy { it.id })?.unitPrice
            }
        val lenta = lentaByKey[key]
        val lentaId = com.mok.buylist.data.lentaStoreId()
        val currentPrice = lenta?.takeIf { address.isNotBlank() && it.address == address && it.channel == "locc" }
            ?.price?.let { com.mok.buylist.data.parsePriceKopecks(it) }
        val catalogStore = if (lenta != null) listOf(lentaId) else emptyList()
        val planned = preferredStoreId?.let(::canonicalStore)?.takeIf { id ->
            id == lentaId || storesById[id]?.deleted == false
        }?.let { listOf(it) }.orEmpty()
        return (linked.keys + paid.keys + catalogStore + planned).distinct().map { storeId ->
            val link = linked[storeId]
            val explicitPrice = link?.priceKopecks
            val isMagnit = storesById[storeId]?.nameKey == com.mok.buylist.data.nameKeyOf("Магнит")
            val magnit = magnitByKey[key]?.takeIf { isMagnit && link != null }
            val storefrontPrice = currentPrice.takeIf { storeId == lentaId }
            val catalogPriceAt = when {
                magnit != null -> magnit.observedAt
                explicitPrice != null -> link?.updatedAt?.takeIf { it > 0L }
                storefrontPrice != null -> lenta?.fetchedAt?.takeIf { it > 0L }
                else -> null
            }
            // Только Лента имеет отдельное ручное переопределение цены витрины.
            // У остальных магазинов происхождение сохранённой цены пока не записывается.
            val source = when {
                explicitPrice != null && storeId == lentaId -> ProductShopPriceSource.LENTA_OVERRIDE
                magnit != null || storefrontPrice != null -> ProductShopPriceSource.CATALOG
                explicitPrice != null && isMagnit -> ProductShopPriceSource.SAVED
                explicitPrice != null -> ProductShopPriceSource.CATALOG
                paid[storeId] != null -> ProductShopPriceSource.PURCHASE
                else -> ProductShopPriceSource.UNKNOWN
            }
            ProductShopPrice(storeId, storesById[storeId]?.name ?: if (storeId == lentaId) "Лента" else "Магазин",
                magnit?.priceKopecks ?: explicitPrice ?: storefrontPrice ?: paid[storeId],
                manual = source == ProductShopPriceSource.LENTA_OVERRIDE, catalogPriceAt = catalogPriceAt,
                source = source)
        }.sortedWith(compareBy<ProductShopPrice> { it.priceKopecks == null }
            .thenBy { it.priceKopecks ?: Long.MAX_VALUE }
            .thenBy { it.storeName.lowercase() })
    }
}

internal fun cheapestShopPrice(prices: List<ProductShopPrice>): ProductShopPrice? =
    prices.filter { it.priceKopecks != null }.minWithOrNull(
        compareBy<ProductShopPrice> { it.priceKopecks!! }.thenBy { it.storeName.lowercase() })

/** Budget conservatively when a custom product has no selected store. */
internal fun highestShopPrice(prices: List<ProductShopPrice>): ProductShopPrice? =
    prices.filter { it.priceKopecks != null }.maxWithOrNull(
        compareBy<ProductShopPrice> { it.priceKopecks ?: 0L }.thenBy { it.storeName.lowercase() })
        ?: prices.singleOrNull()

internal fun displayShopPrice(key: String, prices: List<ProductShopPrice>, preferredStoreId: String? = null): ProductShopPrice? =
    prices.firstOrNull { it.storeId == preferredStoreId } ?: highestShopPrice(prices)
