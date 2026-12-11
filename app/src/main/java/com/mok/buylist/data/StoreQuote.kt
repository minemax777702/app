package com.mok.buylist.data

/** A displayed price is a quote, not an actual purchase. Its condition and
 * origin remain separate from the numeric unit price.
 */
internal enum class StoreQuoteOrigin { SAVED, OUTLET, PURCHASE }

internal data class StoreQuote(val priceKopecks: Long, val origin: StoreQuoteOrigin,
    val at: Long? = null, val priceType: String = "", val outletId: String? = null)

internal fun savedStoreQuote(link: StoreProduct?): StoreQuote? =
    link?.takeUnless { it.deleted }?.priceKopecks?.takeIf { it >= 0 }?.let {
        StoreQuote(it, StoreQuoteOrigin.SAVED, link.updatedAt.takeIf { at -> at > 0 })
    }

internal fun outletStoreQuote(observation: OutletPriceObservation?, weighted: Boolean?): StoreQuote? =
    observation?.takeIf { it.priceKopecks >= 0 && (weighted == null || it.weighted == weighted) }
        ?.let { StoreQuote(it.priceKopecks, StoreQuoteOrigin.OUTLET, it.observedAt, it.priceType, it.outletId) }

internal fun lentaStoreQuote(product: LentaProduct?, address: String, weighted: Boolean?): StoreQuote? =
    product?.takeIf { address.isNotBlank() && it.address == address && it.channel == "locc" &&
        (weighted == null || it.isWeighted == weighted) }?.let { row ->
        parsePriceKopecks(row.price)?.takeIf { it >= 0 }?.let {
            StoreQuote(it, StoreQuoteOrigin.OUTLET, row.fetchedAt.takeIf { at -> at > 0 }, row.priceType,
                row.storeId.takeIf { id -> id > 0 }?.toString())
        }
    }

/** Preserve the established policy: Lenta's explicit override wins; Magnit's
 * selected storefront is preferred to an older saved estimate. Purchases
 * only supply a fallback. Neither path overwrites any input.
 */
internal fun chooseStoreQuote(isMagnit: Boolean, saved: StoreQuote?, outlet: StoreQuote?, purchase: StoreQuote?): StoreQuote? =
    if (isMagnit) outlet ?: saved ?: purchase else saved ?: outlet ?: purchase

internal fun catalogPriceCondition(priceType: String): String? =
    when (priceType.trim().lowercase(java.util.Locale.ROOT)) {
        "card", "loyalty" -> "По карте"
        "regular" -> "Без скидки"
        "sale", "promo", "promotion" -> "Акция"
        else -> null
    }
