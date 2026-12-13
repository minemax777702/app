package com.mok.buylist.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** A fiscal receipt belongs to one archive, independently of other receipts in the trip. */
@Entity(tableName = "archive_receipts", primaryKeys = ["scopeId", "key"], indices = [Index(value = ["scopeId", "archiveUid"])])
data class StoredReceipt(
    val key: String,
    val archiveUid: String,
    val storeId: String,
    val json: String,
    val updatedAt: Long,
    val deleted: Boolean = false,
    @androidx.room.ColumnInfo(defaultValue = "''") val scopeId: String = "",
)

@Entity(tableName = "receipt_links", primaryKeys = ["scopeId", "receiptKey", "lineIndex"])
data class StoredReceiptLink(
    val receiptKey: String,
    val lineIndex: Int,
    val eventIds: String,
    val updatedAt: Long,
    @androidx.room.ColumnInfo(defaultValue = "''") val scopeId: String = "",
) {
    val ids: Set<String> get() = eventIds.split('|').filter { it.isNotBlank() }.toSet()
}

internal fun receiptEventIds(receipt: ReceiptDocument): Set<String> =
    receiptLines(receipt).indices.mapTo(HashSet()) { receiptEntryId(receipt, it) }

/** Only explicit deletion evidence permits retiring a reservation. Clear the
 * entire group, not just its missing member; a fiscal sum cannot be reconciled
 * against a silently shortened group. Never modify receipts or purchase facts.
 */
internal fun retireDeletedReceiptLinks(
    receipts: List<StoredReceipt>, links: List<StoredReceiptLink>,
    archiveIds: Set<String>, deletedArchives: Map<String, Long>,
    deletedEvents: Map<String, Long>,
): List<StoredReceiptLink> {
    val byKey = receipts.associateBy { it.key }
    return links.map { link ->
        if (link.ids.isEmpty()) return@map link
        val receipt = byKey[link.receiptKey] ?: return@map link
        val deletion = (link.ids.mapNotNull(deletedEvents::get) +
            listOfNotNull(deletedArchives[receipt.archiveUid]?.takeIf { receipt.archiveUid !in archiveIds })).maxOrNull()
            ?: return@map link
        val revision = maxOf(link.updatedAt, deletion)
        if (revision == Long.MAX_VALUE) return@map link
        link.copy(eventIds = "", updatedAt = revision + 1)
    }
}

internal fun StoredReceipt.matchesDocument(document: ReceiptDocument): Boolean =
    runCatching { parseReceiptJson(json).sanitizedJson() == document.sanitizedJson() }.getOrDefault(false)

/** Resolve concurrent reservations without discarding their history. A losing link must be reviewed. */
internal fun effectiveReceiptLinks(receipts: List<StoredReceipt>, links: List<StoredReceiptLink>): List<StoredReceiptLink> {
    val active = receipts.filterNot { it.deleted }.associateBy { it.key }
    val fiscalOwners = active.values.flatMap { row ->
        runCatching { parseReceiptJson(row.json) }.getOrNull()?.let { receipt ->
            receiptLines(receipt).indices.map { receiptEntryId(receipt, it) to (row.key to it) }
        }.orEmpty()
    }.toMap()
    val used = HashSet<String>()
    return links.filter { it.receiptKey in active }
        .sortedWith(compareByDescending<StoredReceiptLink> { it.updatedAt }.thenBy { it.receiptKey }.thenBy { it.lineIndex })
        .filter { link ->
            if (link.ids.any { it in used || (fiscalOwners[it] != null && fiscalOwners[it] != (link.receiptKey to link.lineIndex)) }) false
            else { used += link.ids; true }
        }
}

/** Exclude purchases explicitly reserved by other receipts, including imported fiscal rows. */
internal fun availableReceiptPurchases(archive: ArchivedList, selected: StoredReceipt,
    receipts: List<StoredReceipt>, links: List<StoredReceiptLink>, codes: Map<String, Set<String>>): List<ReceiptCandidate> {
    val others = receipts.filter { !it.deleted && it.key != selected.key }
    val otherKeys = others.mapTo(HashSet()) { it.key }
    val archiveEventIds = archive.events.mapNotNull(::decodePurchaseEvent).groupingBy { it.id }.eachCount()
    val sameArchiveKeys = receipts.filter { !it.deleted && it.archiveUid == archive.uid }.mapTo(HashSet()) { it.key }
    val validLinks = links.filter { link -> link.receiptKey in sameArchiveKeys &&
        link.ids.all { archiveEventIds[it] == 1 } }
    val effective = effectiveReceiptLinks(receipts, validLinks)
    val reserved = effective.filter { it.receiptKey in otherKeys }.flatMapTo(HashSet()) { it.ids }
    others.forEach { row -> runCatching { parseReceiptJson(row.json) }.getOrNull()?.let { reserved += receiptEventIds(it) } }
    val groups = effective.filter { it.receiptKey == selected.key }.flatMap { link -> link.ids.map { it to link.eventIds } }.toMap()
    return receiptCandidates(archive, codes, reserved, groups, selected.storeId.takeIf { it.isNotBlank() },
        separateUnlinked = receipts.count { !it.deleted && it.archiveUid == archive.uid } > 1)
}
