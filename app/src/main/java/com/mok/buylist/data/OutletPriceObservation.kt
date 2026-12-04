package com.mok.buylist.data

import androidx.room.Entity
import androidx.room.Index

/** Public storefront evidence, not the actual amount a user paid.
 * Only provider outlet codes are synced, never personal addresses. */
@Entity(
    tableName = "outlet_price_observations",
    primaryKeys = ["provider", "outletId", "productKey", "observedAt"],
    indices = [Index(value = ["synced"]), Index(value = ["provider", "outletId", "productKey"])],
)
data class OutletPriceObservation(
    val provider: String,
    val outletId: String,
    val productKey: String,
    val observedAt: Long,
    val priceKopecks: Long,
    val weighted: Boolean,
    val priceType: String,
    val synced: Boolean = false,
)

internal fun lentaOutletObservation(product: LentaProduct): OutletPriceObservation? {
    if (product.id <= 0L || product.storeId <= 0L || product.channel != "locc" ||
        product.fetchedAt <= 0L || product.isWeighted == null) return null
    val price = parsePriceKopecks(product.price)?.takeIf { it in 0..1_000_000_000L } ?: return null
    return OutletPriceObservation("lenta", product.storeId.toString(), "lenta:" + product.id,
        product.fetchedAt, price, product.isWeighted, product.priceType.take(40))
}

internal fun magnitOutletObservation(product: MagnitProduct): OutletPriceObservation? {
    val price = product.priceKopecks?.takeIf { it in 0..1_000_000_000L } ?: return null
    if (!isMagnitStoreCode(product.outletId) || product.outletId.toLongOrNull() == 0L || product.observedAt <= 0L) return null
    return OutletPriceObservation("magnit", product.outletId, "custom:" + product.catalogId,
        product.observedAt, price, product.isWeighted, "storefront")
}

internal fun latestOutletObservations(rows: List<OutletPriceObservation>, provider: String, outletId: String): List<OutletPriceObservation> =
    rows.filter { it.provider == provider && it.outletId == outletId }
        .groupBy { it.productKey }.values.map { it.maxBy { row -> row.observedAt } }
