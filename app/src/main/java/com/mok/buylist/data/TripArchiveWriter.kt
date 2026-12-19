package com.mok.buylist.data

import com.mok.buylist.sync.TombKind

internal class TripArchiveWriter(
    private val dao: ShoppingDao,
    private val catalogCache: CatalogReadCache,
    private val selectedLentaAddress: () -> String,
    private val prices: (CatalogReadModel) -> ListPriceResolver,
    private val refreshProjection: suspend () -> Unit,
) {
    /** Вызывать внутри транзакции. @return true, если список перенесён в архив. */
    suspend fun finish(allowRemaining: Boolean = false): Boolean {
        if (!allowRemaining && dao.countActive() != 0) return false
        val bought = dao.getBought()
        if (bought.isEmpty()) return false
        // Время похода фиксируется один раз — в момент завершения списка.
        val trip = computeTripTime(bought.map { it.updatedAt })
        val lastPurchaseAt = bought.maxOf { it.updatedAt }
        val completedAt = if (allowRemaining) maxOf(com.mok.buylist.sync.MutationClock.next(), lastPurchaseAt) else lastPurchaseAt
        val uid = archiveUidOf(lastPurchaseAt, bought.map { it.nameKey })
        // Тот же список мог уже прийти от второго телефона: заводить вторую запись не нужно.
        if (dao.archiveIdByUid(uid) == null) {
            val address = selectedLentaAddress()
            val remaining = if (allowRemaining) dao.getItems() else emptyList()
            val model = if (remaining.isEmpty()) null else catalogCache.read()
            val resolver = model?.let(prices)
            val products = model?.products.orEmpty().associateBy { it.id }
            val remainingSnapshots = remaining.map { item ->
                val product = products[item.productId]?.takeIf {
                    address.isNotBlank() && it.address == address && it.channel == "locc"
                }
                val store = item.plannedStoreId.ifBlank { item.plannedPriceStoreId }
                val price = store.takeIf { it.isNotBlank() }?.let {
                    val key = if (item.customProductId.isNotBlank()) customKey(item.customProductId) else "lenta:${item.productId}"
                    resolver?.resolve(key, it, expectedWeighted = item.weightGrams != null) ?: item.plannedPriceKopecks?.takeIf { _ -> item.plannedPriceStoreId == it }
                }
                purchaseEvent(item, product.takeIf { store.isBlank() || store == lentaStoreId() },
                    com.mok.buylist.sync.MutationClock.next(), "", price, storeId = store)
            }
            dao.insertArchived(
                ArchivedList(
                    completedAt = completedAt,
                    itemCount = bought.size,
                    items = bought.joinToString("\n") { it.name },
                    tripMillis = trip.millis,
                    visits = trip.visits,
                    uid = uid,
                    buyers = bought.joinToString("\n") { it.authorId },
                    quantities = bought.joinToString("\n") { it.quantity.toString() },
                    purchaseEvents = bought.joinToString("\n") { it.purchaseEvent },
                    remainingEvents = "v1|" + remainingSnapshots.joinToString("\n"),
                ),
            )
        }
        // Купленное стирается из списка; надгробие не даёт второму телефону вернуть его при обмене.
        dao.upsertTombstones(bought.map { Tombstone(TombKind.ITEM.code, it.nameKey, completedAt) })
        dao.purgeBought()
        refreshProjection()
        return true
    }
}
