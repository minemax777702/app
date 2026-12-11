package com.mok.buylist.ui

import com.mok.buylist.data.ArchivedList
import com.mok.buylist.data.ShoppingItem
import com.mok.buylist.data.PurchaseProjection
import com.mok.buylist.data.decodePurchaseEvent
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class ExpensePurchase(
    val id: String, val productKey: String, val name: String, val trip: String,
    val buyer: String, val at: Long, val quantity: Int, val unitPrice: Long?, val priceType: String = "", val impulsive: Boolean = false,
    val weightGrams: Int? = null,
    val storeId: String = "",
) {
    val total: Long? get() = unitPrice?.let { price ->
        if (weightGrams != null) com.mok.buylist.data.priceForWeight(price, weightGrams)
        else runCatching { Math.multiplyExact(price, quantity.toLong()) }.getOrNull()
    }
}

internal data class ExpenseProduct(val key: String, val name: String, val trips: Int, val units: Long, val total: Long)

/** Снимки архива и текущего похода объединяются по ID события, а не по названию. */
internal fun expensePurchases(
    archive: List<ArchivedList>,
    bought: List<ShoppingItem>,
    projection: List<PurchaseProjection> = emptyList(),
): List<ExpensePurchase> {
    val purchases = mutableListOf<ExpensePurchase>()
    val projected = projection.filter { it.kind == "bought" }
        .groupBy { it.archiveUid to it.lineIndex }
        .mapNotNull { (key, rows) -> rows.singleOrNull()?.let { key to it } }.toMap()
    fun add(encoded: String, name: String, trip: String, fallbackId: String, at: Long, quantity: Int, buyer: String) {
        val event = decodePurchaseEvent(encoded)
        val eventId = event?.id?.takeIf { it.isNotBlank() } ?: fallbackId
        purchases += ExpensePurchase(eventId,
            event?.customProductId?.takeIf { it.isNotBlank() }?.let { "custom:$it" }
                ?: event?.productId?.let { "lenta:$it" } ?: "event:$eventId",
            event?.name ?: name, trip, event?.buyer?.ifBlank { buyer } ?: buyer,
            event?.boughtAt ?: at, event?.quantity ?: quantity, event?.unitPrice, event?.priceType.orEmpty(), event?.impulsive == true, event?.weightGrams,
            event?.storeId.orEmpty().ifBlank {
                if (event?.productId != null && event.customProductId.isBlank())
                    com.mok.buylist.data.lentaStoreId() else ""
            })
    }
    archive.forEach { list ->
        val events = list.events
        val quantities = list.counts
        val buyers = list.buyerIds
        list.names.forEachIndexed { index, name ->
            val raw = events[index]
            val row = projected[list.uid to index]
            val event = if (row != null && row.rawEvent == raw) decodePurchaseEvent(raw) else null
            // The source fingerprint protects against independently delivered Flow
            // emissions after edits. Keep legacy behavior for damaged rows and
            // metadata not yet represented by the new schema.
            if (row == null || event == null || event.id.isBlank() ||
                row.eventId != event.id || row.legacyProductKey == null ||
                row.legacyProductKey != (event.customProductId.takeIf { it.isNotBlank() }?.let { "custom:$it" }
                    ?: event.productId?.let { "lenta:$it" }) ||
                row.name != event.name || row.buyer != event.buyer || row.storeId != event.storeId ||
                row.quantity != event.quantity || row.weightGrams != event.weightGrams ||
                row.unitPriceKopecks != event.unitPrice || row.boughtAt != event.boughtAt) {
                add(raw, name, list.uid, "${list.uid}:$index", list.completedAt, quantities[index], buyers[index])
            } else {
                purchases += ExpensePurchase(
                    event.id, row.legacyProductKey, row.name, list.uid,
                    row.buyer.ifBlank { buyers[index] }, event.boughtAt,
                    event.quantity, row.unitPriceKopecks, event.priceType, event.impulsive,
                    row.weightGrams, row.storeId.ifBlank {
                        if (row.legacyProductKey.startsWith("lenta:")) com.mok.buylist.data.lentaStoreId() else ""
                    })
            }
        }
    }
    bought.filter { it.deleted }.forEach { item ->
        add(item.purchaseEvent, item.name, "active", "active:${item.id}", item.updatedAt, item.quantity, item.authorId)
    }
    return purchases.distinctBy { it.id }
}

internal enum class ExpensePeriod(val title: String) { WEEK("Неделя"), MONTH("Месяц"), YEAR("Год"), ALL("Всё время") }
internal enum class ExpenseInterval(val title: String) { DAY("Дни"), WEEK("Недели"), MONTH("Месяцы") }

internal fun periodStart(period: ExpensePeriod, today: LocalDate): LocalDate? = when (period) {
    ExpensePeriod.WEEK -> today.minusDays(6)
    ExpensePeriod.MONTH -> today.minusMonths(1).plusDays(1)
    ExpensePeriod.YEAR -> today.minusYears(1).plusDays(1)
    ExpensePeriod.ALL -> null
}

internal fun expenseDate(purchase: ExpensePurchase, zone: ZoneId): LocalDate =
    Instant.ofEpochMilli(purchase.at).atZone(zone).toLocalDate()

internal fun expenseSum(purchases: List<ExpensePurchase>): Long = purchases.mapNotNull { it.total }
    .fold(0L) { sum, value -> runCatching { Math.addExact(sum, value) }.getOrDefault(Long.MAX_VALUE) }

internal fun exactExpenseSum(purchases: List<ExpensePurchase>): Long? {
    if (purchases.isEmpty()) return null
    var total = 0L
    for (purchase in purchases) {
        val amount = purchase.total ?: return null
        total = try { Math.addExact(total, amount) } catch (_: ArithmeticException) { return null }
    }
    return total
}

/** Closed lists are visits; the current open list is never a visit. */
internal fun closedTripCount(rows: List<ExpensePurchase>): Int =
    rows.asSequence().map { it.trip }.filter { it != "active" }.distinct().count()

internal fun tripCountLabel(count: Int): String = formatUiCount(count, "поход", "похода", "походов")

/** A visit belongs to the calendar period in which its list was closed. */
internal fun closedTripsForPeriod(archive: List<ArchivedList>, start: LocalDate?, today: LocalDate, zone: ZoneId): List<ArchivedList> =
    archive.filter { list ->
        val day = Instant.ofEpochMilli(list.completedAt).atZone(zone).toLocalDate()
        !day.isAfter(today) && (start == null || !day.isBefore(start))
    }.distinctBy { it.uid }

internal fun expenseProducts(purchases: List<ExpensePurchase>): List<ExpenseProduct> =
    purchases.groupBy { it.productKey }.map { (key, rows) ->
        ExpenseProduct(key, rows.maxBy { it.at }.name, closedTripCount(rows),
            rows.sumOf { it.quantity.toLong() }, expenseSum(rows))
    }.sortedWith(compareByDescending<ExpenseProduct> { it.trips }.thenBy { it.name })

internal fun archiveForPeriod(archive: List<ArchivedList>, start: LocalDate?, today: LocalDate, zone: ZoneId): List<ArchivedList> =
    archive.mapNotNull { list ->
        val indices = list.names.indices.filter { index ->
            val time = decodePurchaseEvent(list.events[index])?.boughtAt ?: list.completedAt
            val day = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
            !day.isAfter(today) && (start == null || !day.isBefore(start))
        }
        if (indices.isEmpty()) null else list.copy(
            itemCount = indices.size,
            items = indices.joinToString("\n") { list.names[it] },
            buyers = indices.joinToString("\n") { list.buyerIds[it] },
            quantities = indices.joinToString("\n") { list.counts[it].toString() },
            purchaseEvents = indices.joinToString("\n") { list.events[it] },
        )
    }

/**
 * When one custom product's barcode resolves to exactly one Lenta identity, show a
 * shared price history. Ambiguous barcode collisions remain separate.
 *
 * This is a read-only projection: neither catalog, nor purchase events are rewritten.
 */
internal fun mergeCatalogPriceHistory(
    purchases: List<ExpensePurchase>,
    customProducts: List<com.mok.buylist.data.CustomProduct>,
    lentaProducts: List<com.mok.buylist.data.LentaProduct>,
    barcodes: List<com.mok.buylist.data.StoredProductBarcode>,
    customBarcodes: List<com.mok.buylist.data.CustomProductBarcode> = emptyList(),
): List<ExpensePurchase> {
    val canonical = com.mok.buylist.data.sharedCatalogIdentities(
        lentaProducts, customProducts, barcodes, customBarcodes)
    return purchases.map { purchase ->
        val sharedKey = canonical[purchase.productKey] ?: purchase.productKey
        if (sharedKey == purchase.productKey) purchase else purchase.copy(productKey = sharedKey)
    }
}
