package com.mok.buylist.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** A fiscal receipt belongs to one archive, independently of other receipts in the trip. */
@Entity(tableName = "archive_receipts", indices = [Index(value = ["archiveUid"])])
data class StoredReceipt(
    @PrimaryKey val key: String,
    val archiveUid: String,
    val storeId: String,
    val json: String,
    val updatedAt: Long,
    val deleted: Boolean = false,
)

@Entity(tableName = "receipt_links", primaryKeys = ["receiptKey", "lineIndex"])
data class StoredReceiptLink(
    val receiptKey: String,
    val lineIndex: Int,
    val eventIds: String,
    val updatedAt: Long,
) {
    val ids: Set<String> get() = eventIds.split('|').filter { it.isNotBlank() }.toSet()
}

internal fun receiptEventIds(receipt: ReceiptDocument): Set<String> =
    receiptLines(receipt).indices.mapTo(HashSet()) { receiptEntryId(receipt, it) }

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
    val effective = effectiveReceiptLinks(receipts, links)
    val reserved = effective.filter { it.receiptKey in otherKeys }.flatMapTo(HashSet()) { it.ids }
    others.forEach { row -> runCatching { parseReceiptJson(row.json) }.getOrNull()?.let { reserved += receiptEventIds(it) } }
    val groups = effective.filter { it.receiptKey == selected.key }.flatMap { link -> link.ids.map { it to link.eventIds } }.toMap()
    return receiptCandidates(archive, codes, reserved, groups, selected.storeId.takeIf { it.isNotBlank() },
        separateUnlinked = receipts.count { !it.deleted && it.archiveUid == archive.uid } > 1)
}
