package com.mok.buylist.data

import java.math.BigInteger
import java.security.MessageDigest

/** Read-only projection for comparing archive migrations, not a second write path. */
internal data class HistoricalPurchase(
    val archiveUid: String,
    val index: Int,
    val event: PurchaseEvent,
    val paidKopecks: Long?,
)

internal data class PurchaseHistoryInventory(
    val purchases: List<HistoricalPurchase>,
    val paidKopecks: BigInteger,
    val paidByStore: Map<String, BigInteger>,
    val receiptDigests: Map<String, String>,
    val issues: Set<String>,
)

private fun PurchaseEvent.paidAmount(): Long? =
    lineAmountKopecks(unitPrice, quantity, weightGrams)

/** Compare fiscal receipts against their own linked purchases, not the entire trip total.
 * Detached receipts and cleared links are retained but are not active reservations.
 */
internal fun purchaseHistoryInventory(
    archives: List<ArchivedList>,
    receipts: List<StoredReceipt>,
    links: List<StoredReceiptLink>,
): PurchaseHistoryInventory {
    val issues = sortedSetOf<String>()
    val purchases = mutableListOf<HistoricalPurchase>()
    val archiveIds = archives.map { it.uid }.toSet()
    archives.groupBy { it.uid }.filterValues { it.size > 1 }.keys.forEach {
        issues.add("archive:$it:duplicate-uid")
    }
    for (archive in archives.sortedBy { it.uid }) {
        val names = archive.names
        val counts = archive.counts
        val rawEvents = if (archive.purchaseEvents.isEmpty()) emptyList() else archive.purchaseEvents.split('\n')
        if (archive.itemCount != names.size) issues.add("archive:${archive.uid}:item-count")
        if (rawEvents.size != names.size) issues.add("archive:${archive.uid}:event-count")
        if (archive.quantities.isNotEmpty() && archive.quantities.split('\n').size != names.size)
            issues.add("archive:${archive.uid}:quantity-count")
        if (archive.buyers.isNotEmpty() && archive.buyers.split('\n').size != names.size)
            issues.add("archive:${archive.uid}:buyer-count")
        for (index in 0 until maxOf(names.size, rawEvents.size)) {
            val prefix = "archive:${archive.uid}:$index"
            val event = decodePurchaseEvent(rawEvents.getOrNull(index).orEmpty())
            if (event == null) {
                issues.add("$prefix:unreadable-event")
                continue
            }
            if (event.id.isBlank()) issues.add("$prefix:missing-event-id")
            if (index >= names.size) issues.add("$prefix:missing-name")
            if (index < names.size && counts[index] != event.quantity) issues.add("$prefix:quantity-mismatch")
            val amount = event.paidAmount()
            if (amount == null) issues.add("$prefix:unknown-paid-amount")
            purchases.add(HistoricalPurchase(archive.uid, index, event, amount))
        }
    }
    val byEvent = purchases.groupBy { it.event.id }
    byEvent.filterValues { it.size > 1 }.keys.forEach { issues.add("purchase:$it:duplicate-event-id") }
    val digests = sortedMapOf<String, String>()
    receipts.groupBy { it.key }.filterValues { it.size > 1 }.keys.forEach {
        issues.add("receipt:$it:duplicate-key")
    }
    links.groupBy { it.receiptKey to it.lineIndex }.filterValues { it.size > 1 }.keys.forEach { (key, index) ->
        issues.add("link:$key:$index:duplicate-row")
    }
    val activeReceipts = receipts.filterNot { it.deleted }.associateBy { it.key }
    val documents = mutableMapOf<String, ReceiptDocument>()
    for (row in receipts.sortedBy { it.key }) {
        digests[row.key] = MessageDigest.getInstance("SHA-256")
            .digest(row.json.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        if (row.deleted) continue
        if (row.archiveUid !in archiveIds) issues.add("receipt:${row.key}:missing-archive")
        val document = runCatching { parseReceiptJson(row.json) }.getOrNull()
        if (document == null || document.key != row.key) {
            issues.add("receipt:${row.key}:invalid-fiscal-payload")
            continue
        }
        documents[row.key] = document
    }
    val reserved = mutableMapOf<String, String>()
    val fiscalOwners = documents.flatMap { (key, document) ->
        receiptLines(document).indices.map { receiptEntryId(document, it) to (key to it) }
    }.toMap()
    val validLines = mutableSetOf<Pair<String, Int>>()
    for (link in links.sortedWith(compareBy<StoredReceiptLink> { it.receiptKey }.thenBy { it.lineIndex })) {
        if (link.ids.isEmpty()) continue
        val key = "${link.receiptKey}:${link.lineIndex}"
        val row = activeReceipts[link.receiptKey]
        if (row == null) {
            if (link.receiptKey !in digests) issues.add("link:$key:missing-receipt")
            continue
        }
        if (row.archiveUid !in archiveIds) {
            issues.add("link:$key:missing-archive")
            continue
        }
        val line = documents[row.key]?.let(::receiptLines)?.getOrNull(link.lineIndex)
        if (line == null) {
            issues.add("link:$key:missing-fiscal-line")
            continue
        }
        val events = link.ids.mapNotNull { id ->
            val owner = reserved.putIfAbsent(id, key)
            if (owner != null && owner != key) issues.add("purchase:$id:multiple-receipt-links")
            val fiscalOwner = fiscalOwners[id]
            if (fiscalOwner != null && fiscalOwner != (row.key to link.lineIndex)) {
                issues.add("link:$key:foreign-fiscal-event")
                return@mapNotNull null
            }
            val purchase = byEvent[id]?.singleOrNull()
            if (purchase == null || purchase.archiveUid != row.archiveUid) {
                issues.add("link:$key:missing-or-foreign-purchase")
                null
            } else purchase
        }
        if (events.size != link.ids.size || events.any { it.paidKopecks == null }) continue
        val total = events.fold(BigInteger.ZERO) { amount, purchase -> amount + BigInteger.valueOf(purchase.paidKopecks!!) }
        if (total != BigInteger.valueOf(line.sum)) issues.add("link:$key:amount-mismatch")
        else validLines.add(row.key to link.lineIndex)
    }
    for ((key, document) in documents) {
        receiptLines(document).indices.filter { (key to it) !in validLines }.forEach {
            issues.add("receipt:$key:$it:unreconciled-line")
        }
    }
    val totals = purchases.filter { it.paidKopecks != null }.groupBy { it.event.storeId }.mapValues { (_, rows) ->
        rows.fold(BigInteger.ZERO) { sum, row -> sum + BigInteger.valueOf(row.paidKopecks!!) }
    }.toSortedMap()
    return PurchaseHistoryInventory(purchases, totals.values.fold(BigInteger.ZERO, BigInteger::add), totals, digests, issues)
}
