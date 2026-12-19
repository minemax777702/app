package com.mok.buylist.ui

import com.mok.buylist.data.CustomProduct
import com.mok.buylist.data.ShoppingItem
import com.mok.buylist.data.ShoppingStore
import com.mok.buylist.data.lentaStoreId

/** Одна версия цен для строк, итогов и выбора магазина. Кэш индекса
 * используется из нескольких фоновых вычислений и главного потока. */
internal class ShoppingPriceSnapshot(
    private val index: ProductShopPriceIndex,
    val aliases: Map<String, String>,
    custom: List<CustomProduct>,
    shops: List<ShoppingStore>,
    val address: String,
) {
    val customByKey = custom.associateBy { "custom:${it.id}" }
    private val storeNames = shops.associate { it.id to it.name }

    @Synchronized
    fun prices(key: String, store: String?): List<ProductShopPrice> = index.prices(key, store)

    fun forItem(item: ShoppingItem, key: String, store: String?): List<ProductShopPrice> {
        val offers = prices(key, store)
        val saved = item.plannedPriceKopecks ?: return offers
        val id = item.plannedPriceStoreId
        if (id.isBlank()) return offers
        val savedStore = aliases["store:$id"]?.removePrefix("store:") ?: id
        if ((store != null && store != savedStore) || offers.any { it.storeId == savedStore && it.priceKopecks != null })
            return offers
        return offers.filterNot { it.storeId == savedStore } + ProductShopPrice(savedStore,
            storeNames[savedStore] ?: if (savedStore == lentaStoreId()) "Лента" else "Магазин",
            saved, source = ProductShopPriceSource.SAVED)
    }
}
