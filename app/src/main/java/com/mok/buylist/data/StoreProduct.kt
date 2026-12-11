package com.mok.buylist.data

import androidx.room.Entity
import androidx.room.Index

/**
 * A product can be offered by multiple stores, with an independent optional
 * known unit price (per piece or per kg). Actual purchases remain immutable
 * events, not overwritten by this catalog estimate.
 */
@Entity(
    tableName = "store_products",
    primaryKeys = ["storeId", "productKey"],
    indices = [Index(value = ["productKey"])],
)
data class StoreProduct(
    val storeId: String,
    val productKey: String,
    val priceKopecks: Long? = null,
    val updatedAt: Long = 0L,
    val deleted: Boolean = false,
)

/** Only missing/deleted links are recreated after a confirmed purchase. */
internal fun linkForConfirmedPurchase(
    storeId: String,
    productKey: String,
    at: Long,
    existing: StoreProduct?,
): StoreProduct? {
    if (storeId.isBlank() || productKey.isBlank() || existing?.deleted == false)
        return null
    return StoreProduct(
        storeId = storeId,
        productKey = productKey,
        priceKopecks = existing?.priceKopecks,
        updatedAt = maxOf(at, (existing?.updatedAt ?: 0L) + 1),
        deleted = false,
    )
}

/** A parent deletion closes only active memberships of that exact identity.
 * Price and legacy identifiers remain intact for history and explicit restore.
 */
internal fun retiredStoreMemberships(rows: List<StoreProduct>, at: Long,
    matches: (StoreProduct) -> Boolean): List<StoreProduct> =
    rows.filter { !it.deleted && matches(it) }.map {
        it.copy(deleted = true, updatedAt = maxOf(at, it.updatedAt + 1))
    }
