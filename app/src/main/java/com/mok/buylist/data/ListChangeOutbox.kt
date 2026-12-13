package com.mok.buylist.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.withTransaction
import com.mok.buylist.sync.Snapshot

/** Durable sequence of changed list and catalog rows, scoped to one workspace DB.
 * Legacy full snapshots remain authoritative during the transition.
 */
@Entity(tableName = "list_outbox_changes", indices = [Index(value = ["scopeId", "sequence"])])
data class ListOutboxChange(
    @PrimaryKey(autoGenerate = true) val sequence: Long = 0,
    val entityType: String,
    val entityKey: String,
    val operation: String,
    @androidx.room.ColumnInfo(defaultValue = "''") val scopeId: String = "",
)

@Entity(tableName = "list_outbox_scope", primaryKeys = ["scopeId", "id"])
data class ListOutboxScope(
    val id: Int = 1,
    val accountId: String,
    val listId: String,
    val acknowledgedRevision: Long = -1,
    val acknowledgedSequence: Long = 0,
    @androidx.room.ColumnInfo(defaultValue = "''") val scopeId: String = "",
)

internal data class ListSyncEnvelope(val snapshot: Snapshot, val watermark: Long)

/** Acknowledge only the rows covered by the same transaction that exported
 * the uploaded snapshot. A concurrent offline edit always has a larger sequence.
 * The ledger is not a new server protocol and never replays a stale snapshot.
 */
internal class ListChangeOutbox(private val db: AppDatabase, private val accountId: String, private val listId: String, private val scopeId: String = "") {
    private val dao = db.shoppingDao(scopeId)
    private suspend fun scope(): ListOutboxScope {
        val scope = checkNotNull(dao.getListOutboxScope())
        check(scope.accountId == accountId && scope.listId == listId) { "List outbox scope changed" }
        return scope
    }

    suspend fun enable() = db.withTransaction {
        require(accountId.isNotBlank() && listId.isNotBlank())
        val existing = dao.getListOutboxScope()
        if (existing != null) scope()
        else dao.putListOutboxScope(ListOutboxScope(accountId = accountId, listId = listId))
        val sqlite = db.openHelper.writableDatabase
        // Every source table has a stable local key. Capture updates to both
        // identities if an old compatibility writer changes a primary key.
        val keys = linkedMapOf(
            "items" to "id",
            "archived_lists" to "uid",
            "archive_receipts" to "`key`",
            "receipt_links" to "receiptKey || ':' || @.lineIndex",
            "tombstones" to "kind || ':' || @.target",
            "users" to "id",
            "lenta_products" to "id",
            "product_barcodes" to "productId || ':' || @.code",
            "custom_products" to "id",
            "stores" to "id",
            "custom_product_barcodes" to "length(@.productId) || ':' || @.productId || @.code",
            "store_products" to "length(@.storeId) || ':' || @.storeId || @.productKey",
        )
        // Повторная установка безопасна. Для обновлённой версии очереди нужен
        // один полный снимок: прежние изменения каталога могли не попасть в журнал.
        val installed = sqlite.query("SELECT name FROM sqlite_master WHERE type='trigger' AND name LIKE 'list_outbox_%'").use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
        val missingTables = keys.filterKeys { table ->
            listOf("insert", "update", "delete").any { "list_outbox_${table}_$it" !in installed }
        }
        val needsBootstrap = existing == null || missingTables.isNotEmpty()
        // The account catalog opens this database for each durable transaction.
        // Do not execute DDL for the 36 triggers on every capture or ACK.
        for ((table, key) in missingTables) {
            fun rowKey(prefix: String): String {
                val expression = if (key.startsWith("length(")) key.replace("@", prefix) else "$prefix.${key.replace("@", prefix)}"
                return "CAST($expression AS TEXT)"
            }
            val oldKey = rowKey("OLD")
            val newKey = rowKey("NEW")
            val privateRow = table in setOf("items", "archived_lists", "archive_receipts", "receipt_links", "users", "tombstones")
            val oldScope = if (privateRow) "OLD.scopeId" else "''"
            val newScope = if (privateRow) "NEW.scopeId" else "''"
            fun guard(scope: String) = "WHEN EXISTS(SELECT 1 FROM list_outbox_scope WHERE id=1 AND scopeId=$scope)"
            sqlite.execSQL("CREATE TRIGGER IF NOT EXISTS list_outbox_${table}_insert AFTER INSERT ON $table ${guard(newScope)} BEGIN INSERT INTO list_outbox_changes(scopeId,entityType,entityKey,operation) VALUES($newScope,'$table',$newKey,'upsert'); END")
            sqlite.execSQL("CREATE TRIGGER IF NOT EXISTS list_outbox_${table}_delete AFTER DELETE ON $table ${guard(oldScope)} BEGIN INSERT INTO list_outbox_changes(scopeId,entityType,entityKey,operation) VALUES($oldScope,'$table',$oldKey,'delete'); END")
            sqlite.execSQL("CREATE TRIGGER IF NOT EXISTS list_outbox_${table}_update AFTER UPDATE ON $table ${guard(newScope)} BEGIN INSERT INTO list_outbox_changes(scopeId,entityType,entityKey,operation) SELECT $oldScope,'$table',$oldKey,'delete' WHERE $oldKey <> $newKey; INSERT INTO list_outbox_changes(scopeId,entityType,entityKey,operation) VALUES($newScope,'$table',$newKey,'upsert'); END")
        }
        // Existing offline data predates the triggers. Keep a bootstrap marker
        // until its first complete snapshot is acknowledged.
        if (needsBootstrap) dao.appendListOutboxChange(ListOutboxChange(entityType = "snapshot", entityKey = "bootstrap", operation = "upsert"))
    }

    suspend fun capture(export: suspend () -> Snapshot): ListSyncEnvelope = db.withTransaction {
        val state = scope()
        val snapshot = export()
        ListSyncEnvelope(snapshot, dao.listOutboxWatermark() ?: state.acknowledgedSequence)
    }

    suspend fun acknowledge(revision: Long, watermark: Long) = db.withTransaction {
        val state = scope()
        require(revision >= 0 && watermark >= 0)
        if (revision < state.acknowledgedRevision || watermark < state.acknowledgedSequence) return@withTransaction
        val latest = dao.listOutboxWatermark() ?: state.acknowledgedSequence
        check(watermark <= latest) { "Cannot acknowledge an unexported sequence" }
        dao.acknowledgeListOutbox(watermark)
        dao.putListOutboxScope(state.copy(acknowledgedRevision = revision, acknowledgedSequence = watermark))
    }
}
