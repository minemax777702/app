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
        product.observedAt, price, product.isWeighted,
        if (product.oldPriceKopecks?.let { it > price } == true) "promotion" else "storefront")
}

internal fun latestOutletObservations(rows: List<OutletPriceObservation>, provider: String, outletId: String): List<OutletPriceObservation> =
    rows.filter { it.provider == provider && it.outletId == outletId }
        .groupBy { it.productKey to it.weighted }.values.map { it.maxBy { row -> row.observedAt } }

/** Price is not part of identity: the first stored server row wins. */
internal data class OutletObservationKey(val provider: String, val outletId: String,
    val productKey: String, val observedAt: Long)

internal fun OutletPriceObservation.observationKey() =
    OutletObservationKey(provider, outletId, productKey, observedAt)

/** Interleave replicas so a large or rejected backlog cannot monopolize a batch. */
internal fun outletUploadBatch(pages: List<List<OutletPriceObservation>>, limit: Int = 200): List<OutletPriceObservation> {
    require(limit in 1..200)
    val seen = hashSetOf<OutletObservationKey>()
    return buildList {
        for (index in 0 until (pages.maxOfOrNull { it.size } ?: 0)) {
            for (page in pages) {
                val row = page.getOrNull(index) ?: continue
                if (seen.add(row.observationKey())) add(row)
                if (size == limit) return@buildList
            }
        }
    }
}

/** Only an exact stored observation is an acknowledgement. Older servers
 * return only latest rows; absent keys must remain queued.
 */
internal fun confirmedOutletPrices(sent: List<OutletPriceObservation>,
    serverRows: List<OutletPriceObservation>): List<OutletPriceObservation> {
    val keys = sent.mapTo(hashSetOf()) { it.observationKey() }
    return serverRows.filter { it.observationKey() in keys }
        .distinctBy { it.observationKey() }.map { it.copy(synced = true) }
}
