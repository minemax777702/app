package com.mok.buylist.ui

/**
 * Purchase statistics are computed from historical events only. A missing price
 * counts as an item, never as a zero-cost purchase.
 */
internal data class PurchaseCoverage(
    val purchases: Int,
    val priced: Int,
    val unpriced: Int,
    val amount: Long,
    val distinctProducts: Int,
    val units: Long,
)

internal fun purchaseCoverage(rows: List<ExpensePurchase>): PurchaseCoverage {
    val priced = rows.filter { it.total != null }
    return PurchaseCoverage(
        purchases = rows.size,
        priced = priced.size,
        unpriced = rows.size - priced.size,
        amount = expenseSum(priced),
        distinctProducts = rows.map { it.productKey }.distinct().size,
        units = rows.sumOf { it.quantity.toLong() },
    )
}

internal data class StoreExpenseSummary(
    val id: String,
    val events: Int,
    val trips: Int,
    val priced: Int,
    val total: Long,
)

internal fun expenseByStore(rows: List<ExpensePurchase>): List<StoreExpenseSummary> =
    rows.groupBy { it.storeId }.map { (id, purchases) ->
        StoreExpenseSummary(id, purchases.size, closedTripCount(purchases), purchases.count { it.total != null },
            expenseSum(purchases))
    }.sortedWith(compareByDescending<StoreExpenseSummary> { it.total }
        .thenByDescending { it.events }.thenBy { it.id })

internal data class FrequentProductSummary(
    val key: String,
    val name: String,
    val purchases: Int,
    val trips: Int,
    val units: Long,
    val knownTotal: Long,
)

internal fun frequentProducts(rows: List<ExpensePurchase>): List<FrequentProductSummary> =
    rows.groupBy { it.productKey }.map { (key, purchases) ->
        FrequentProductSummary(key, purchases.maxBy { it.at }.name, purchases.size, closedTripCount(purchases),
            purchases.sumOf { it.quantity.toLong() }, expenseSum(purchases))
    }.sortedWith(compareByDescending<FrequentProductSummary> { it.trips }
        .thenByDescending { it.units }.thenBy { it.name })

// One immutable result for a period and buyer. Missing prices remain unknown.
internal data class ExpensePanelProjection(
    val start: java.time.LocalDate?,
    val selected: List<ExpensePurchase>,
    val coverage: PurchaseCoverage,
    val allCoverage: PurchaseCoverage,
    val byStore: List<StoreExpenseSummary>,
    val closedByStore: Map<String, StoreExpenseSummary>,
    val topProducts: List<FrequentProductSummary>,
    val closedByProduct: Map<String, FrequentProductSummary>,
    val pricedProductKeys: Set<String>,
    val averageCheck: Long?,
    val priceExtremes: List<ExpensePurchase>,
    val impulseCoverage: PurchaseCoverage,
    val impulseGroups: List<List<ExpensePurchase>>,
)

internal fun expensePanelProjection(
    all: List<ExpensePurchase>,
    userId: String?,
    start: java.time.LocalDate?,
    today: java.time.LocalDate,
    zone: java.time.ZoneId,
    closedIds: Set<String>,
    familyIndex: ShoppingFamilyIndex?,
    section: Int,
): ExpensePanelProjection {
    val mine = all.filter { userId == null || it.buyer == userId }
    val selected = mine.filter {
        val day = expenseDate(it, zone)
        !day.isAfter(today) && (start == null || !day.isBefore(start))
    }
    val closed = if (section in 0..2) mine.filter { it.trip in closedIds } else emptyList()
    val pricedClosed = if (section == 0) closed.filter { it.total != null } else emptyList()
    val pricedTrips = closedTripCount(pricedClosed)
    val grouped = if (section == 2) familyIndex?.groupedPurchases(selected) ?: selected else emptyList()
    val closedByProduct = if (section == 2) {
        frequentProducts(familyIndex?.groupedPurchases(closed) ?: closed).associateBy { it.key }
    } else emptyMap()
    val priced = if (section == 2) selected.filter { it.unitPrice != null } else emptyList()
    val impulsive = if (section == 2) selected.filter { it.impulsive } else emptyList()
    return ExpensePanelProjection(
        start = start,
        selected = selected,
        coverage = purchaseCoverage(selected),
        allCoverage = purchaseCoverage(if (section == 0) mine else emptyList()),
        byStore = if (section == 1) expenseByStore(selected) else emptyList(),
        closedByStore = if (section == 1) expenseByStore(closed).associateBy { it.id } else emptyMap(),
        topProducts = frequentProducts(grouped).sortedWith(
            compareByDescending<FrequentProductSummary> { closedByProduct[it.key]?.trips ?: 0 }
                .thenByDescending { it.units }.thenBy { it.name }
        ),
        closedByProduct = closedByProduct,
        pricedProductKeys = grouped.filter { it.total != null }.mapTo(HashSet()) { it.productKey },
        averageCheck = if (pricedTrips > 0) expenseSum(pricedClosed) / pricedTrips else null,
        priceExtremes = if (priced.isEmpty()) emptyList() else listOf(
            priced.minBy { it.unitPrice!! }, priced.maxBy { it.unitPrice!! }
        ),
        impulseCoverage = purchaseCoverage(impulsive),
        impulseGroups = impulsive.groupBy { it.trip }.values.sortedByDescending { rows -> rows.maxOf { it.at } },
    )
}
