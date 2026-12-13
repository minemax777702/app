package com.mok.buylist.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.sqlite.db.SupportSQLiteDatabase
import java.security.MessageDigest

/** Private, append-only record of the exact legacy row at a historical revision.
 * Keep the original fiscal JSON, archive strings and receipt links independently
 * of the mutable display projection. Never include these rows in the catalog.
 */
@Entity(tableName = "history_revisions", indices = [Index(value = ["scopeId", "entityType", "entityKey", "sequence"])])
data class HistoryRevision(
    @PrimaryKey(autoGenerate = true) val sequence: Long = 0,
    val entityType: String,
    val entityKey: String,
    val operation: String,
    val archiveUid: String,
    val storeId: String,
    val payload: String,
    val names: String,
    val buyers: String,
    val quantities: String,
    val remaining: String,
    val itemCount: Int?,
    val tripMillis: Long?,
    val visits: Int?,
    val sourceAt: Long,
    val deleted: Boolean,
    val recordedAt: Long,
    val fiscalDigest: String?,
    @androidx.room.ColumnInfo(defaultValue = "''") val scopeId: String = "",
)

internal fun fiscalPayloadDigest(payload: String): String = MessageDigest.getInstance("SHA-256")
    .digest(payload.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

internal object HistoryRevisionTracking {
    const val CREATE_TABLE = "CREATE TABLE IF NOT EXISTS history_revisions (sequence INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, entityType TEXT NOT NULL, entityKey TEXT NOT NULL, operation TEXT NOT NULL, archiveUid TEXT NOT NULL, storeId TEXT NOT NULL, payload TEXT NOT NULL, names TEXT NOT NULL, buyers TEXT NOT NULL, quantities TEXT NOT NULL, remaining TEXT NOT NULL, itemCount INTEGER, tripMillis INTEGER, visits INTEGER, sourceAt INTEGER NOT NULL, deleted INTEGER NOT NULL, recordedAt INTEGER NOT NULL, fiscalDigest TEXT)"
    const val CREATE_INDEX = "CREATE INDEX IF NOT EXISTS index_history_revisions_entityType_entityKey_sequence ON history_revisions(entityType,entityKey,sequence)"

    private const val columns = "entityType,entityKey,operation,archiveUid,storeId,payload,names,buyers,quantities,remaining,itemCount,tripMillis,visits,sourceAt,deleted,recordedAt,fiscalDigest"
    private const val recorded = "CAST(strftime('%s','now') AS INTEGER)*1000"

    private data class Source(val table: String, val type: String, val values: (String) -> List<String>)

    private val sources = listOf(
        Source("archive_receipts", "receipt") { row -> listOf("$row.`key`", "$row.archiveUid", "$row.storeId", "$row.json",
            "''", "''", "''", "''", "NULL", "NULL", "NULL", "$row.updatedAt", "$row.deleted") },
        Source("archived_lists", "archive") { row -> listOf("$row.uid", "$row.uid", "''", "$row.purchaseEvents",
            "$row.items", "$row.buyers", "$row.quantities", "$row.remainingEvents", "$row.itemCount", "$row.tripMillis",
            "$row.visits", "$row.completedAt", "0") },
        Source("receipt_links", "receipt-link") { row -> listOf("$row.receiptKey || ':' || $row.lineIndex", "''", "''", "$row.eventIds",
            "''", "''", "''", "''", "NULL", "NULL", "NULL", "$row.updatedAt", "0") },
    )

    private fun select(source: Source, row: String, operation: String): String {
        val fields = source.values(row)
        return (listOf("'${source.type}'", fields.first(), "'$operation'") + fields.drop(1) + listOf(recorded, "NULL")).joinToString(",")
    }

    /** Migration baseline plus future transactional mutations. No SQL JSON
     * extension required, and no trigger touches current purchase facts.
     */
    fun install(db: SupportSQLiteDatabase, backfill: Boolean, scoped: Boolean = false) {
        val targetColumns = if (scoped) "scopeId,$columns" else columns
        for (source in sources) {
            if (backfill) {
                val values = select(source, "original", "baseline")
                db.execSQL("INSERT INTO history_revisions($targetColumns) SELECT ${if (scoped) "original.scopeId," else ""}$values FROM ${source.table} original")
            }
            for (event in listOf("INSERT", "UPDATE", "DELETE")) {
                val row = if (event == "DELETE") "OLD" else "NEW"
                val operation = if (event == "DELETE") "delete" else "snapshot"
                val changed = if (event == "UPDATE") {
                    " WHEN " + source.values("OLD").zip(source.values("NEW"))
                        .joinToString(" OR ") { (old, new) -> "($old) IS NOT ($new)" }
                } else ""
                val values = select(source, row, operation)
                db.execSQL("CREATE TRIGGER IF NOT EXISTS history_${source.table}_${event.lowercase(java.util.Locale.ROOT)} AFTER $event ON ${source.table}$changed BEGIN INSERT INTO history_revisions($targetColumns) VALUES (${if (scoped) "$row.scopeId," else ""}$values); END")
            }
        }
    }
}

/** Resolver evidence is a local decision record, not a protected global merge. */
@Entity(tableName = "normalization_evidence", indices = [Index(value = ["sourceKey", "sourceUpdatedAt"])])
data class NormalizationEvidence(
    @PrimaryKey val jobKey: String,
    val sourceKey: String,
    val sourceUpdatedAt: Long,
    val provider: String,
    val status: String,
    val targetKey: String?,
    val candidateKeys: String,
    val checkedAt: Long,
)

internal fun normalizationEvidence(product: CustomProduct, provider: String, scope: String,
    match: ReceiptCatalogMatch, status: String, target: String? = null,
    now: Long = System.currentTimeMillis()): NormalizationEvidence =
    NormalizationEvidence(receiptNormalizationKey(product, provider, scope), customKey(product.id), product.updatedAt,
        provider, status, target, match.options.map { it.key }.distinct().sorted().joinToString("\n"), now)
