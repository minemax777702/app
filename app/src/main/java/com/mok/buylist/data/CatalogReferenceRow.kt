package com.mok.buylist.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import com.mok.buylist.sync.Snapshot
import com.mok.buylist.sync.TombKind

/** Typed durable references preserve source identity and a separately resolved
 * authoritative redirect. A historical purchase is never re-keyed by a name
 * match or a heuristic barcode association.
 */
@Entity(
    tableName = "catalog_references",
    primaryKeys = ["scopeId", "ownerType", "ownerKey", "role"],
    foreignKeys = [
        ForeignKey(entity = CatalogIdentityMapping::class, parentColumns = ["productUuid"], childColumns = ["productUuid"]),
        ForeignKey(entity = CatalogIdentityMapping::class, parentColumns = ["productUuid"], childColumns = ["resolvedUuid"]),
    ],
    indices = [Index(value = ["productUuid"]), Index(value = ["resolvedUuid"]), Index(value = ["legacyKey"])],
)
data class CatalogReferenceRow(
    val ownerType: String,
    val ownerKey: String,
    val role: String,
    val legacyKey: String?,
    val productUuid: String?,
    val resolvedUuid: String?,
    val status: String,
    @androidx.room.ColumnInfo(defaultValue = "''") val scopeId: String = "",
)

/** Length-prefixed tuple encoding avoids collisions even in imported legacy keys. */
private fun referenceKey(vararg parts: String): String = parts.joinToString("") { "${it.length}:$it" }

internal fun materializeCatalogReferences(
    source: Snapshot,
    items: List<ShoppingItem>,
    purchases: List<PurchaseProjection>,
    observations: List<OutletPriceObservation>,
    inventory: CatalogUuidInventory,
    verified: Map<String, String>,
): List<CatalogReferenceRow> {
    val result = mutableListOf<CatalogReferenceRow>()
    val conflicts = inventory.collisions.values.flatten().toSet()
    // A conflicting or cyclic redirect is not a terminal identity. Quarantine
    // both it and every source that would otherwise resolve to that node.
    val rawRedirects = source.tombs.filter { it.kind == TombKind.PRODUCT && it.key.startsWith("catalog-redirect:") }
        .mapNotNull { tomb ->
            val parts = tomb.key.removePrefix("catalog-redirect:").split('>')
            if (parts.size == 2 && !parts[0].startsWith("store:")) parts[0] to parts[1] else null
        }
    val rejectedRedirects = rawRedirects.map { it.first }.filter { it !in inventory.redirects }.toSet()
    fun add(type: String, owner: String, role: String, key: String?, problem: String? = null) {
        val target = key?.let { inventory.redirects[it] ?: it }
        val originalUuid = key?.let(verified::get)
        val targetUuid = target?.let(verified::get)
        val status = when {
            problem != null -> problem
            key == null -> "missing-key"
            key in rejectedRedirects || target in rejectedRedirects -> "redirect-conflict"
            key in conflicts || target in conflicts -> "uuid-conflict"
            key in inventory.invalidKeys || target in inventory.invalidKeys -> "invalid-key"
            originalUuid == null || targetUuid == null -> "unmapped"
            target in inventory.missingCards -> "missing-card"
            target != key -> "redirected"
            else -> "mapped"
        }
        result += CatalogReferenceRow(type, owner, role, key, originalUuid,
            targetUuid.takeIf { status == "mapped" || status == "redirected" }, status)
    }
    fun addProduct(type: String, owner: String, role: String, reference: CatalogProductReference,
        problem: String? = null) {
        add(type, owner, role, reference.key, problem ?: reference.problem)
        if (reference.keys.size > 1) {
            for ((index, key) in reference.keys.withIndex()) {
                // Preserve both original reservations, but never expose either
                // as the resolved identity of an ambiguous source row.
                add(type, owner, "$role-source-$index", key, problem ?: "multiple-keys")
            }
        }
    }
    fun addPurchase(type: String, owner: String, role: String, row: PurchaseProjection,
        problem: String? = null) {
        if (row.legacyProductKey != null) {
            add(type, owner, role, row.legacyProductKey, problem)
            return
        }
        val event = decodePurchaseEvent(row.rawEvent)
        if (event == null) add(type, owner, role, null, problem ?: "unreadable-event")
        else addProduct(type, owner, role, catalogProductReference(event.productId, event.customProductId), problem)
    }
    for (item in items) {
        addProduct("item", item.id, "product", catalogProductReference(item.productId, item.customProductId))
        if (item.purchaseEvent.isNotBlank()) {
            val event = decodePurchaseEvent(item.purchaseEvent)
            if (event == null) add("item", item.id, "purchase", null, "unreadable-event")
            else addProduct("item", item.id, "purchase", catalogProductReference(event.productId, event.customProductId))
        }
    }
    for (row in purchases) {
        addPurchase("purchase", referenceKey(row.archiveUid, row.kind, row.lineIndex.toString()), "product", row)
    }
    val events = purchases.filter { it.kind == "bought" && !it.eventId.isNullOrBlank() }.groupBy { it.eventId }
    val receipts = source.receipts.associateBy { it.key }
    for (link in source.receiptLinks) {
        for (eventId in link.ids.sorted()) {
            val owner = referenceKey(link.receiptKey, link.lineIndex.toString(), eventId)
            val matches = events[eventId].orEmpty()
            val purchase = matches.singleOrNull()
            val receipt = receipts[link.receiptKey]
            val issue = when {
                receipt == null -> "missing-receipt"
                receipt.deleted -> "historical-receipt"
                matches.isEmpty() -> "missing-event"
                matches.size > 1 -> "duplicate-event"
                purchase?.archiveUid != receipt.archiveUid -> "foreign-event"
                else -> null
            }
            if (purchase == null) add("receipt-link", owner, "purchase", null, issue)
            else addPurchase("receipt-link", owner, "purchase", purchase, issue)
        }
    }
    source.products.forEach { product -> add("card", "lenta:${product.id}", "product", "lenta:${product.id}") }
    source.customProducts.forEach { product -> add("card", customKey(product.id), "product", customKey(product.id)) }
    source.productBarcodes.forEach {
        add("barcode", referenceKey("lenta:${it.productId}", it.code), "claim", "lenta:${it.productId}")
    }
    source.customProductBarcodes.forEach {
        add("barcode", referenceKey(customKey(it.productId), it.code), "claim", customKey(it.productId))
    }
    source.storeProducts.forEach {
        val owner = referenceKey(it.storeId, it.productKey)
        add("store-product", owner, "membership", it.productKey)
        if (it.priceKopecks != null) add("store-product", owner, "manual-price", it.productKey)
    }
    observations.forEach {
        add("outlet-price", referenceKey(it.provider, it.outletId, it.productKey, it.observedAt.toString()), "product", it.productKey)
    }
    source.hidden.forEach { row ->
        typedCatalogKey(row.key)?.let { add("hidden", row.key, "product", it) }
    }
    source.tombs.filter { it.kind == TombKind.ITEM || it.kind == TombKind.HIDDEN }.forEach { tomb ->
        typedCatalogKey(tomb.key)?.let {
            add("list-tombstone", referenceKey(tomb.kind.code.toString(), tomb.key), "product", it)
        }
    }
    source.tombs.filter { it.kind == TombKind.PRODUCT }.forEach { tomb ->
        val raw = tomb.key
        when {
            raw.startsWith("catalog-redirect:") -> {
                val parts = raw.removePrefix("catalog-redirect:").split('>')
                if (parts.size == 2 && !parts[0].startsWith("store:")) {
                    add("redirect", raw, "source", parts[0])
                    add("redirect", raw, "target", parts[1])
                }
            }
            raw.toLongOrNull() != null -> add("tombstone", raw, "product", "lenta:$raw")
            raw.startsWith("custom:") || raw.startsWith("lenta:") -> add("tombstone", raw, "product", raw)
        }
    }
    return result
}
