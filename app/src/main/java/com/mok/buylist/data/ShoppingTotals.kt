package com.mok.buylist.data

import java.math.BigDecimal
import java.math.RoundingMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Base64
import java.util.UUID

/** Цена из витрины передаётся строкой; непонятное значение не превращаем в ноль. */
internal fun parsePriceKopecks(raw: String): Long? = try {
    val price = BigDecimal(raw.trim().replace(',', '.'))
    if (price.signum() < 0) null else price.movePointRight(2).setScale(0, RoundingMode.UNNECESSARY).longValueExact()
} catch (_: NumberFormatException) {
    null
} catch (_: ArithmeticException) {
    null
}

internal fun parseWeightGrams(raw: String): Int? = try {
    if (raw.isBlank()) 1000 else BigDecimal(raw.trim().replace(',', '.')).movePointRight(3)
        .setScale(0, RoundingMode.UNNECESSARY).intValueExact().takeIf { it in 1..999000 }
} catch (_: NumberFormatException) { null } catch (_: ArithmeticException) { null }

internal fun priceForWeight(price: Long, grams: Int): Long? = try {
    if (price < 0 || grams !in 1..999000) null else BigDecimal.valueOf(price).multiply(BigDecimal.valueOf(grams.toLong()))
        .divide(BigDecimal.valueOf(1000), 0, RoundingMode.HALF_UP).longValueExact()
} catch (_: ArithmeticException) { null }

/** Единый расчёт позиции для покупок, статистики и сверки миграций. */
internal fun lineAmountKopecks(price: Long?, quantity: Int, weightGrams: Int?): Long? {
    if (price == null || price < 0 || quantity !in 1..999) return null
    if (weightGrams != null) return if (quantity == 1) priceForWeight(price, weightGrams) else null
    return try { Math.multiplyExact(price, quantity.toLong()) } catch (_: ArithmeticException) { null }
}

internal data class PricedLine(val quantity: Int, val bought: Boolean, val unitPriceKopecks: Long?, val weightGrams: Int? = null)
internal data class PartialAmount(val kopecks: Long, val known: Int, val unknown: Int)
internal data class ShoppingTotals(val total: PartialAmount, val remaining: PartialAmount)

/**
 * Unit price for a planned list item. Confirmed receipt prices are handled
 * separately; here we use the cheapest known store offer, then the personal
 * estimate when no offer is available.
 *
 * Aliases must come from sharedCatalogIdentities so linked Lenta/custom items
 * use the same price without merging ambiguous barcodes.
 */
internal fun plannedUnitPrice(
    item: ShoppingItem,
    products: List<LentaProduct>,
    address: String,
    customProducts: List<CustomProduct>,
    storeProducts: List<StoreProduct>,
    aliases: Map<String, String> = emptyMap(),
): Long? {
    val key = when {
        item.customProductId.isNotBlank() -> customKey(item.customProductId)
        item.productId > 0 -> "lenta:${item.productId}"
        else -> return null
    }
    val identity = aliases[key] ?: key
    val weighted = item.weightGrams != null
    val knownUnits = (products.filter { (aliases["lenta:${it.id}"] ?: "lenta:${it.id}") == identity }
        .mapNotNull { it.isWeighted } + customProducts.filter { !it.deleted && (aliases[customKey(it.id)] ?: customKey(it.id)) == identity }
        .map { it.isWeighted }).distinct()
    if (knownUnits.any { it != weighted }) return null
    val selected = item.plannedStoreId.takeIf { it.isNotBlank() }?.let { aliases["store:$it"]?.removePrefix("store:") ?: it }
    val storeOffer = storeProducts.asSequence()
        .filter { selected == null || (aliases["store:${it.storeId}"]?.removePrefix("store:") ?: it.storeId) == selected }
        .filter { !it.deleted && it.priceKopecks != null && it.priceKopecks >= 0 }
        .filter { (aliases[it.productKey] ?: it.productKey) == identity }
        .mapNotNull { it.priceKopecks }
        .minOrNull()
    val catalogOffer = latestLentaQuote(products.filter {
        (aliases["lenta:${it.id}"] ?: "lenta:${it.id}") == identity
    }, address, knownUnits.singleOrNull())?.priceKopecks.takeIf { selected == null || selected == lentaStoreId() }
    if (selected == lentaStoreId()) return storeOffer ?: catalogOffer
    val offers = listOfNotNull(storeOffer, catalogOffer)
    if (offers.isNotEmpty()) return offers.minOrNull()
    if (selected != null) return null
    return customProducts.asSequence()
        .filter { !it.deleted && (aliases[customKey(it.id)] ?: customKey(it.id)) == identity }
        .mapNotNull { it.estimatedPriceKopecks?.takeIf { price -> price >= 0 } }
        .minOrNull()
}

/** Переходный снимок до появления идентификатора товара в строке списка на этапе 07. */
internal data class PurchaseEvent(
    val id: String, val productId: Long?, val name: String, val unitPrice: Long?,
    val priceType: String, val quantity: Int, val boughtAt: Long, val buyer: String,
    val address: String, val channel: String, val fetchedAt: Long, val impulsive: Boolean = false, val weightGrams: Int? = null,
    val customProductId: String = "", val storeId: String = "",
    val revisedAt: Long = 0,
)

internal fun purchaseEvent(item: ShoppingItem, product: LentaProduct?, now: Long, buyer: String, priceOverride: Long? = null, impulsive: Boolean = false, storeId: String = ""): String {
    val compatible = product.takeIf { storeId.isBlank() || storeId == lentaStoreId() }
        ?.takeIf { it.isWeighted == null || it.isWeighted == (item.weightGrams != null) }
    val observed = compatible?.price?.let(::parsePriceKopecks)
    // An override that differs from the storefront is not evidence of its
    // card/regular/promotion condition. Preserve the paid amount independently.
    val offer = compatible.takeIf { observed != null && (priceOverride == null || priceOverride == observed) }
    return encodePurchaseEvent(PurchaseEvent(UUID.randomUUID().toString(), item.productId.takeIf { it > 0 } ?: product?.id, item.name,
        priceOverride ?: observed, offer?.priceType.orEmpty(), item.quantity,
        now, buyer, offer?.address.orEmpty(), offer?.channel.orEmpty(), offer?.fetchedAt ?: 0, impulsive,
        item.weightGrams, item.customProductId, storeId))
}

internal fun encodePurchaseEvent(event: PurchaseEvent): String {
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).use { out ->
        out.writeUTF(event.id); out.writeLong(event.productId ?: 0)
        out.writeUTF(event.name); out.writeLong(event.unitPrice ?: -1)
        out.writeUTF(event.priceType); out.writeInt(event.quantity); out.writeLong(event.boughtAt)
        out.writeUTF(event.buyer); out.writeUTF(event.address); out.writeUTF(event.channel)
        out.writeLong(event.fetchedAt)
        out.writeBoolean(event.impulsive)
        out.writeInt(event.weightGrams ?: -1)
        out.writeUTF(event.customProductId)
        out.writeUTF(event.storeId)
        out.writeLong(event.revisedAt)
    }
    return Base64.getEncoder().encodeToString(bytes.toByteArray())
}

internal fun decodePurchaseEvent(encoded: String): PurchaseEvent? = runCatching {
    DataInputStream(ByteArrayInputStream(Base64.getDecoder().decode(encoded))).use { input ->
        PurchaseEvent(input.readUTF(), input.readLong().takeIf { it > 0 }, input.readUTF(),
            input.readLong().takeIf { it >= 0 }, input.readUTF(), input.readInt(), input.readLong(),
            input.readUTF(), input.readUTF(), input.readUTF(), input.readLong(), if (input.available() > 0) input.readBoolean() else false,
            if (input.available() >= 4) input.readInt().takeIf { it in 1..999000 } else null,
            if (input.available() > 0) input.readUTF() else "",
            if (input.available() > 0) input.readUTF() else "",
            if (input.available() >= 8) input.readLong() else 0) 
    }
}.getOrNull()

/** Preserve immutable event ID and purchase time when correcting the paid price or shop. */
internal fun amendPurchaseEvent(encoded: String, unitPrice: Long?, storeId: String, revisedAt: Long,
    quantity: Int? = null, weightGrams: Int? = null, replaceUnit: Boolean = false): String? {
    if (unitPrice != null && unitPrice < 0) return null
    val event = decodePurchaseEvent(encoded) ?: return null
    if (quantity != null && (quantity !in 1..999 || (!replaceUnit && event.weightGrams != null && quantity != 1))) return null
    if (weightGrams != null && ((!replaceUnit && event.weightGrams == null) || weightGrams !in 1..999000)) return null
    if (replaceUnit && (quantity == null || (weightGrams != null && quantity != 1))) return null
    val movedAwayFromLenta = storeId != lentaStoreId() && storeId != event.storeId && event.channel.isNotBlank()
    return encodePurchaseEvent(event.copy(unitPrice = unitPrice, storeId = storeId,
        priceType = if (movedAwayFromLenta) "" else event.priceType,
        address = if (movedAwayFromLenta) "" else event.address,
        channel = if (movedAwayFromLenta) "" else event.channel,
        fetchedAt = if (movedAwayFromLenta) 0L else event.fetchedAt,
        quantity = quantity ?: event.quantity, weightGrams = if (replaceUnit) weightGrams else weightGrams ?: event.weightGrams,
        revisedAt = maxOf(revisedAt, event.revisedAt + 1)))
}

internal fun reassignPurchaseEvent(encoded: String, old: String, new: String): String {
    val event = decodePurchaseEvent(encoded) ?: return encoded
    return if (event.buyer == old) encodePurchaseEvent(event.copy(buyer = new)) else encoded
}

/** Покупатель события первичен; для старых записей используется параллельный список покупателей. */
internal fun archivePurchaseBuyerIds(archive: ArchivedList): List<String> =
    archive.events.mapIndexed { index, encoded ->
        decodePurchaseEvent(encoded)?.buyer?.takeIf { it.isNotBlank() } ?: archive.buyerIds[index]
    }

/** Меняем только покупателя и ревизию покупки, сохраняя её идентификатор и все остальные поля.
 * Без устойчивого идентификатора события заменять покупателя небезопасно: старый снимок
 * может вернуть исходную строку как отдельную покупку при слиянии.
 */
internal fun reassignArchiveBuyer(archive: ArchivedList, sourceId: String, targetId: String, revisedAt: Long): ArchivedList? {
    require(sourceId != targetId && targetId.isNotBlank())
    val buyers = archivePurchaseBuyerIds(archive)
    val affected = buyers.indices.filter { buyers[it] == sourceId }
    if (affected.isEmpty()) return archive
    val events = archive.events.toMutableList()
    val updatedBuyers = archive.buyerIds.toMutableList()
    for (index in affected) {
        val event = decodePurchaseEvent(events[index])?.takeIf { it.id.isNotBlank() } ?: return null
        require(revisedAt > event.revisedAt)
        events[index] = encodePurchaseEvent(event.copy(buyer = targetId, revisedAt = revisedAt))
        updatedBuyers[index] = targetId
    }
    return archive.copy(buyers = updatedBuyers.joinToString("\n"), purchaseEvents = events.joinToString("\n"))
}

/** Переполнение учитывается как неизвестная цена, а не как отрицательная сумма. */
internal fun calculateShoppingTotals(lines: List<PricedLine>): ShoppingTotals {
    fun amount(selected: List<PricedLine>): PartialAmount {
        var sum = 0L
        var known = 0
        var unknown = 0
        for (line in selected) {
            val value = lineAmountKopecks(line.unitPriceKopecks, line.quantity, line.weightGrams)
            val next = try { value?.let { Math.addExact(sum, it) } } catch (_: ArithmeticException) { null }
            if (next == null) unknown++ else { sum = next; known++ }
        }
        return PartialAmount(sum, known, unknown)
    }
    return ShoppingTotals(amount(lines), amount(lines.filterNot { it.bought }))
}

/**
 * Archive expenses are based solely on confirmed purchase events.
 * Remaining planned products are an inventory snapshot, not money spent.
 */
internal fun archivedPurchaseTotal(archive: ArchivedList): PartialAmount {
    val events = archive.events
    val counts = archive.counts
    val lines = events.mapIndexed { index, encoded ->
        val event = decodePurchaseEvent(encoded)
        PricedLine(
            quantity = event?.quantity ?: counts[index],
            bought = true,
            unitPriceKopecks = event?.unitPrice,
            weightGrams = event?.weightGrams,
        )
    }
    return calculateShoppingTotals(lines).total
}
