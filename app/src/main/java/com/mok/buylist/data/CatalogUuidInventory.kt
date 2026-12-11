package com.mok.buylist.data

import com.mok.buylist.sync.Snapshot
import com.mok.buylist.sync.TombKind
import java.util.UUID

/** Read-only migration inventory. Keep original identifiers and authoritative redirects. */
internal data class CatalogUuidInventory(
    val ids: Map<String, UUID>,
    val missingCards: Set<String>,
    val invalidKeys: Set<String>,
    val collisions: Map<UUID, Set<String>>,
    val unresolvedReferences: Set<String>,
    val redirects: Map<String, String>,
) {
    val readyForReferenceMigration: Boolean
        get() = missingCards.isEmpty() && invalidKeys.isEmpty() &&
            collisions.isEmpty() && unresolvedReferences.isEmpty()
}

/** Preserve existing UUIDs and deterministically map historical keys.
 * Never use a product title, price or heuristic alias to generate identity.
 */
internal fun candidateCatalogUuid(key: String): UUID? {
    if (key.startsWith("custom:")) {
        val value = key.removePrefix("custom:")
        if (value.isBlank() || value.any { it.isWhitespace() || it.isISOControl() }) return null
        val existing = runCatching { UUID.fromString(value) }.getOrNull()
        if (existing != null && existing.toString().equals(value, ignoreCase = true)) return existing
    } else if (key.startsWith("lenta:")) {
        val value = key.removePrefix("lenta:")
        val numeric = value.toLongOrNull() ?: return null
        if (numeric <= 0 || numeric.toString() != value) return null
    } else return null
    return UUID.nameUUIDFromBytes(("buylist:catalog-identity:v1:" + key).toByteArray(Charsets.UTF_8))
}

/** Collect local snapshot and outlet keys before any schema change.
 * Unreadable purchases and missing cards are reported, not repaired by guessing.
 */
internal fun catalogUuidInventory(snapshot: Snapshot, observations: List<OutletPriceObservation> = emptyList()): CatalogUuidInventory {
    val cards = sortedSetOf<String>()
    snapshot.products.forEach { cards.add("lenta:${it.id}") }
    snapshot.customProducts.forEach { cards.add(customKey(it.id)) }
    val references = sortedSetOf<String>()
    val unresolved = sortedSetOf<String>()
    fun productReference(productId: Long?, customId: String, origin: String) {
        val hasLenta = productId != null && productId != 0L
        val hasCustom = customId.isNotBlank()
        if (hasLenta) references.add("lenta:$productId")
        if (hasCustom) references.add(customKey(customId))
        if (hasLenta && hasCustom) unresolved.add("$origin:multiple-product-keys")
        if (!hasLenta && !hasCustom) unresolved.add("$origin:no-product-key")
    }
    fun eventReference(encoded: String, origin: String) {
        val event = decodePurchaseEvent(encoded)
        if (event == null) unresolved.add("$origin:unreadable-event")
        else productReference(event.productId, event.customProductId, origin)
    }
    snapshot.items.forEachIndexed { index, item ->
        productReference(item.productId, item.customProductId, "item:$index")
        if (item.purchaseEvent.isNotBlank()) eventReference(item.purchaseEvent, "item-event:$index")
    }
    snapshot.archives.forEach { archive ->
        for (index in 0 until maxOf(archive.names.size, archive.purchaseEvents.size)) {
            eventReference(archive.purchaseEvents.getOrNull(index).orEmpty(), "archive:${archive.uid}:$index")
        }
        if (archive.remainingEvents.startsWith("v1|")) {
            archive.remainingEvents.removePrefix("v1|").split('\n').filter { it.isNotBlank() }
                .forEachIndexed { index, event -> eventReference(event, "remaining:${archive.uid}:$index") }
        } else if (archive.remainingEvents.isNotBlank()) {
            unresolved.add("remaining:${archive.uid}:unknown-format")
        }
    }
    snapshot.productBarcodes.forEach { references.add("lenta:${it.productId}") }
    snapshot.customProductBarcodes.forEach { references.add(customKey(it.productId)) }
    snapshot.storeProducts.forEach { references.add(it.productKey) }
    observations.forEach { references.add(it.productKey) }
    val redirects = catalogRedirects(snapshot.tombs)
    val historicalKeys = sortedSetOf<String>()
    snapshot.tombs.filter { it.kind == TombKind.PRODUCT }.forEach { tomb ->
        if (tomb.key.startsWith("catalog-redirect:")) {
            val parts = tomb.key.removePrefix("catalog-redirect:").split('>')
            if (parts.size != 2 || parts[0] !in redirects) unresolved.add("redirect:${tomb.key}")
            if (parts.size == 2 && parts.all { it.startsWith("store:") }) return@forEach
            if (parts.size == 2) {
                historicalKeys.add(parts[0])
                references.add(parts[1])
            }
        } else if (tomb.key.toLongOrNull() != null) {
            historicalKeys.add("lenta:${tomb.key}")
        } else if (tomb.key.startsWith("custom:") || tomb.key.startsWith("lenta:")) {
            historicalKeys.add(tomb.key)
        } else {
            unresolved.add("tombstone:${tomb.key}:unknown-product-key")
        }
    }
    val all = (cards + references + historicalKeys).toSortedSet()
    val candidates = all.mapNotNull { key -> candidateCatalogUuid(key)?.let { key to it } }.toMap()
    val collisions = candidates.entries.groupBy { it.value }.filterValues { it.size > 1 }
        .mapValues { (_, rows) -> rows.mapTo(sortedSetOf()) { it.key } }
    val conflicted = collisions.values.flatten().toSet()
    return CatalogUuidInventory(
        ids = candidates.filterKeys { it !in conflicted },
        missingCards = references - cards - historicalKeys,
        invalidKeys = all - candidates.keys,
        collisions = collisions,
        unresolvedReferences = unresolved,
        redirects = redirects.filterKeys { !it.startsWith("store:") },
    )
}
