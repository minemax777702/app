package com.mok.buylist.ui

import com.mok.buylist.data.ShoppingStore
import com.mok.buylist.data.StoreProduct
import com.mok.buylist.data.CustomProduct
import com.mok.buylist.data.StoreQuote
import com.mok.buylist.data.StoreQuoteOrigin
import com.mok.buylist.data.chooseStoreQuote
import com.mok.buylist.data.savedStoreQuote
import com.mok.buylist.data.outletStoreQuote
import com.mok.buylist.data.lentaStoreQuote
import com.mok.buylist.data.catalogPriceCondition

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
    val priceType: String = "",
    val outletId: String? = null,
) {
    val sourceLabel: String get() =
        if (source == ProductShopPriceSource.CATALOG)
            listOfNotNull(source.label, catalogPriceCondition(priceType)).joinToString(" · ")
        else source.label
}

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
    customProducts: List<CustomProduct> = emptyList(),
): List<ProductShopPrice> {
    return ProductShopPriceIndex(stores, links, purchases, aliases, catalog, address, magnitOffers, customProducts).prices(productKey)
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
    customProducts: List<CustomProduct> = emptyList(),
) {
    private fun canonical(key: String) = aliases[key] ?: key
    private fun canonicalStore(id: String) = aliases["store:$id"]?.removePrefix("store:") ?: id
    private val storesById = stores.distinctBy { it.id }.associateBy { it.id }
    private fun isAvailable(storeId: String) = storesById[storeId]?.deleted != true
    private val linksByKey = links.asSequence().filter { !it.deleted && isAvailable(canonicalStore(it.storeId)) }.groupBy { canonical(it.productKey) }
    private val purchasesByKey = purchases.asSequence()
        .filter { it.storeId.isNotBlank() && isAvailable(canonicalStore(it.storeId)) }.groupBy { canonical(it.productKey) }
    private val lentaByKey = catalog.groupBy { canonical("lenta:${it.id}") }
    private val units = (catalog.mapNotNull { product -> product.isWeighted?.let { canonical("lenta:${product.id}") to it } } +
        customProducts.filterNot { it.deleted }.map { canonical("custom:${it.id}") to it.isWeighted })
        .groupBy({ it.first }, { it.second }).mapValues { (_, values) -> values.toSet() }
    // Callers supply one selected outlet; fail closed if a mixed batch arrives.
    private val magnitByKey = magnitOffers.filter { it.provider == "magnit" }
        .takeIf { rows -> rows.map { it.outletId }.distinct().size <= 1 }.orEmpty()
        .groupBy { canonical(it.productKey) }

    // The index belongs to one immutable input snapshot. Cache only the common
    // unplanned lookup; selected-store queries retain their distinct semantics.
    private val priceCache = java.util.concurrent.ConcurrentHashMap<String, List<ProductShopPrice>>()

    fun prices(productKey: String, preferredStoreId: String? = null): List<ProductShopPrice> {
        val key = canonical(productKey)
        if (preferredStoreId != null) return computePrices(key, preferredStoreId)
        return priceCache.computeIfAbsent(key) { computePrices(it, null) }
    }

    private fun computePrices(key: String, preferredStoreId: String?): List<ProductShopPrice> {
        val linked = linksByKey[key].orEmpty().groupBy { canonicalStore(it.storeId) }
        val knownUnits = units[key].orEmpty()
        val conflictingUnits = knownUnits.size > 1
        val weighted = knownUnits.singleOrNull()
        val paid = purchasesByKey[key].orEmpty().groupBy { canonicalStore(it.storeId) }
            .mapValues { (_, rows) ->
                rows.filter { it.unitPrice?.let { price -> price >= 0 } == true &&
                    (weighted == null || (it.weightGrams != null) == weighted) }
                    .maxWithOrNull(compareBy<ExpensePurchase> { it.at }.thenBy { it.id })?.unitPrice
            }
        val lenta = lentaByKey[key].orEmpty()
        val lentaId = com.mok.buylist.data.lentaStoreId()
        val currentPrice = lenta.asSequence().mapNotNull { lentaStoreQuote(it, address, weighted) }
            .maxWithOrNull(compareBy<StoreQuote> { it.at ?: 0L }.thenBy { it.outletId.orEmpty() }
                .thenBy { it.priceKopecks }.thenBy { it.priceType })
        val catalogStore = if (lenta.isNotEmpty()) listOf(lentaId) else emptyList()
        val planned = preferredStoreId?.let(::canonicalStore)?.takeIf { id ->
            id == lentaId || storesById[id]?.deleted == false
        }?.let { listOf(it) }.orEmpty()
        return (linked.keys + paid.keys + catalogStore + planned).distinct().map { storeId ->
            val memberships = linked[storeId].orEmpty()
            val link = memberships.filter { it.priceKopecks != null }
                .maxWithOrNull(compareBy<StoreProduct> { it.updatedAt }.thenBy { it.productKey })
            val isMagnit = storesById[storeId]?.nameKey == com.mok.buylist.data.nameKeyOf("Магнит")
            val magnit = magnitByKey[key].orEmpty()
                .filter { weighted == null || it.weighted == weighted }
                .maxWithOrNull(compareBy<com.mok.buylist.data.OutletPriceObservation> { it.observedAt }.thenBy { it.productKey })
                .takeIf { isMagnit && memberships.isNotEmpty() }
            val storefront = if (isMagnit) outletStoreQuote(magnit, weighted) else currentPrice.takeIf { storeId == lentaId }
            val saved = savedStoreQuote(link)
            val historical = paid[storeId]?.let { StoreQuote(it, StoreQuoteOrigin.PURCHASE) }
            // Несовместимые единицы не дают достоверной цены по объединённому ключу.
            val quote = if (conflictingUnits) null else chooseStoreQuote(isMagnit, saved, storefront, historical)
            val source = when (quote?.origin) {
                StoreQuoteOrigin.SAVED -> when {
                    storeId == lentaId -> ProductShopPriceSource.LENTA_OVERRIDE
                    isMagnit -> ProductShopPriceSource.SAVED
                    else -> ProductShopPriceSource.CATALOG
                }
                StoreQuoteOrigin.OUTLET -> ProductShopPriceSource.CATALOG
                StoreQuoteOrigin.PURCHASE -> ProductShopPriceSource.PURCHASE
                null -> ProductShopPriceSource.UNKNOWN
            }
            ProductShopPrice(storeId, storesById[storeId]?.name ?: if (storeId == lentaId) "Лента" else "Магазин",
                quote?.priceKopecks, manual = source == ProductShopPriceSource.LENTA_OVERRIDE,
                catalogPriceAt = quote?.at, source = source,
                priceType = quote?.priceType.orEmpty(), outletId = quote?.outletId)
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
