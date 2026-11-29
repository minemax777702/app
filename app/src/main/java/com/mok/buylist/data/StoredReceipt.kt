package com.mok.buylist.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** A fiscal receipt belongs to one archive, independently of other receipts in the trip. */
@Entity(tableName = "archive_receipts", indices = [Index("archiveUid")])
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

/** Exclude purchases explicitly reserved by other receipts, including imported fiscal rows. */
internal fun availableReceiptPurchases(archive: ArchivedList, selected: StoredReceipt,
    receipts: List<StoredReceipt>, links: List<StoredReceiptLink>, codes: Map<String, Set<String>>): List<ReceiptCandidate> {
    val others = receipts.filter { !it.deleted && it.key != selected.key }
    val otherKeys = others.mapTo(HashSet()) { it.key }
    val reserved = links.filter { it.receiptKey in otherKeys }.flatMapTo(HashSet()) { it.ids }
    others.forEach { row -> runCatching { parseReceiptJson(row.json) }.getOrNull()?.let { reserved += receiptEventIds(it) } }
    val ownIds = links.filter { it.receiptKey == selected.key }.flatMapTo(HashSet()) { it.ids }
    runCatching { parseReceiptJson(selected.json) }.getOrNull()?.let { ownIds += receiptEventIds(it) }
    return receiptCandidates(archive, codes, reserved, ownIds, selected.storeId)
}
