package com.mok.buylist.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** User-owned catalog entry. UUID is portable across synced devices. */
@Entity(tableName = "custom_products")
data class CustomProduct(
    @PrimaryKey val id: String,
    val name: String,
    val barcode: String = "",
    val updatedAt: Long,
    val deleted: Boolean = false,
    val estimatedPriceKopecks: Long? = null,
    @ColumnInfo(defaultValue = "0") val isWeighted: Boolean = false,
)

/** One shared store directory; blank storeId on a purchase means unspecified. */
@Entity(tableName = "stores", indices = [Index(value = ["nameKey"])])
data class ShoppingStore(
    @PrimaryKey val id: String,
    val name: String,
    val nameKey: String = nameKeyOf(name),
    val updatedAt: Long,
    val deleted: Boolean = false,
)

/** A source-specific catalog ID is kept stable, even if another source has the same barcode. */
fun customKey(id: String): String = "custom:$id"

/** Stable across devices: the same written store name resolves to one synced ID. */
fun stableStoreId(name: String): String = java.util.UUID.nameUUIDFromBytes(
    "buylist:store:${nameKeyOf(name)}".toByteArray(Charsets.UTF_8)
).toString()

/** Reserved non-editable directory entry for the Lenta catalog. */
fun lentaStoreId(): String = stableStoreId("Лента")

/** Built-in directory entries are suggestions until a user saves a product or selects a store.
 * Do not publish empty stores ahead of the first shared-catalog download. */
internal val STANDARD_CHAINS = listOf("Магнит", "Пятёрочка", "Чижик", "Перекрёсток")

internal fun preferredChainStore(name: String, stores: List<ShoppingStore>, links: List<StoreProduct>): ShoppingStore? {
    val key = nameKeyOf(name)
    val counts = links.filterNot { it.deleted }.groupingBy { it.storeId }.eachCount()
    return stores.filter { !it.deleted && it.nameKey == key }
        .sortedWith(compareByDescending<ShoppingStore> { counts[it.id] ?: 0 }
            .thenBy { it.id == stableStoreId(name) }.thenBy { it.id })
        .firstOrNull()
}

internal fun standardStoreDirectory(stores: List<ShoppingStore>, links: List<StoreProduct>): List<ShoppingStore> {
    val result = stores.toMutableList()
    for (name in STANDARD_CHAINS) {
        val key = nameKeyOf(name)
        val stable = stableStoreId(name)
        val existing = stores.filter { it.nameKey == key || it.id == stable }
        if (existing.isEmpty()) result.add(ShoppingStore(stable, name, updatedAt = 0L))
        // Hide only the empty deterministic row created by the old eager seeding.
        // Preserve the actual records, historical IDs and every nonempty store.
        val preferred = preferredChainStore(name, stores, links)
        if (preferred != null && preferred.id != stable &&
            links.none { it.storeId == stable }) {
            result.removeAll { it.id == stable && !it.deleted && it.nameKey == key }
        }
    }
    val lenta = ShoppingStore(lentaStoreId(), "Лента", updatedAt = 0L)
    if (result.none { it.id == lenta.id && !it.deleted }) {
        result.removeAll { it.id == lenta.id }
        result.add(lenta)
    }
    return result.sortedWith(compareBy<ShoppingStore> { it.nameKey }.thenBy { it.id })
}
