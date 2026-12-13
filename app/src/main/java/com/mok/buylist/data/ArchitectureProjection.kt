package com.mok.buylist.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.withTransaction
import com.mok.buylist.sync.Snapshot

/** Permanent reservation: never recycle an identity when a card disappears. */
@Entity(tableName = "catalog_identity_map", indices = [Index(value = ["productUuid"], unique = true)])
data class CatalogIdentityMapping(@PrimaryKey val legacyKey: String, val productUuid: String)

@Entity(tableName = "trip_projection", primaryKeys = ["scopeId", "uid"])
data class TripProjection(val uid: String, val completedAt: Long, val itemCount: Int,
    val tripMillis: Long, val visits: Int,
    @androidx.room.ColumnInfo(defaultValue = "''") val scopeId: String = "",
)

/** Preserve both legacy position and event ID; malformed or duplicate event IDs are not discarded. */
@Entity(tableName = "purchase_projection", primaryKeys = ["scopeId", "archiveUid", "kind", "lineIndex"],
    indices = [Index(value = ["eventId"]), Index(value = ["productUuid"])])
data class PurchaseProjection(val archiveUid: String, val kind: String, val lineIndex: Int,
    val eventId: String?, val legacyProductKey: String?, val productUuid: String?,
    val name: String, val buyer: String, val storeId: String, val quantity: Int?,
    val weightGrams: Int?, val unitPriceKopecks: Long?, val paidKopecks: Long?,
    val boughtAt: Long?, val rawEvent: String,
    @androidx.room.ColumnInfo(defaultValue = "''") val scopeId: String = "",
)

/** Fiscal source rows are not aggregated. groupedIndex bridges the legacy receipt-link index. */
@Entity(tableName = "fiscal_line_projection", primaryKeys = ["scopeId", "receiptKey", "lineIndex"])
data class FiscalLineProjection(val receiptKey: String, val lineIndex: Int, val groupedIndex: Int,
    val name: String, val unit: Int, val quantity: String, val unitPriceKopecks: Long,
    val sumKopecks: Long, val barcode: String,
    @androidx.room.ColumnInfo(defaultValue = "''") val scopeId: String = "",
)

@Entity(tableName = "architecture_projection_issues", primaryKeys = ["scopeId", "issue"])
data class ArchitectureProjectionIssue(val issue: String, @androidx.room.ColumnInfo(defaultValue = "''") val scopeId: String = "")

@Entity(tableName = "architecture_projection_state", primaryKeys = ["scopeId", "id"])
data class ArchitectureProjectionState(val id: Int = 1, val dirty: Boolean = true, @androidx.room.ColumnInfo(defaultValue = "''") val scopeId: String = "")

@Entity(tableName = "normalization_jobs", indices = [Index(value = ["nextAt"])])
data class NormalizationJob(@PrimaryKey val jobKey: String, val failures: Int, val nextAt: Long,
    val updatedAt: Long) {
    internal fun attempt() = ReceiptNormalizationAttempt(failures, nextAt, updatedAt)
}

/** Rebuildable shadow tables. They must not be used for writes or totals until reconciliation.
 * The persistent identity map is intentionally not cleared with the shadow rows.
 */
internal class ArchitectureProjection(private val db: AppDatabase, scopeId: String = "") {
    private val dao = db.shoppingDao(scopeId)

    private fun installDirtyTracking() {
        val sqlite = db.openHelper.writableDatabase
        val installed = sqlite.query("SELECT name FROM sqlite_master WHERE type='trigger' AND name LIKE 'architecture_dirty_%'").use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
        for (table in listOf("items", "archived_lists", "archive_receipts", "receipt_links",
            "lenta_products", "custom_products", "product_barcodes", "custom_product_barcodes",
            "store_products", "stores", "tombstones", "outlet_price_observations")) {
            for (operation in listOf("INSERT", "UPDATE", "DELETE")) {
                val trigger = "architecture_dirty_${table}_${operation.lowercase(java.util.Locale.ROOT)}"
                if (trigger in installed) continue
                val row = if (operation == "DELETE") "OLD" else "NEW"
                val scope = when (table) {
                    "items", "archived_lists", "archive_receipts", "receipt_links" -> " AND scopeId=$row.scopeId"
                    "tombstones" -> " AND ($row.kind=5 OR scopeId=$row.scopeId)"
                    else -> ""
                }
                sqlite.execSQL("CREATE TRIGGER IF NOT EXISTS $trigger AFTER $operation ON $table BEGIN UPDATE architecture_projection_state SET dirty=1 WHERE id=1$scope; END")
            }
        }
    }

    /** Source snapshot must be obtained inside this same Room transaction. */
    suspend fun refresh(snapshot: suspend () -> Snapshot) = db.withTransaction {
        // Backfill the digest of the exact fiscal payload, including versions
        // already superseded or detached. Only the digest column is mutable.
        while (true) {
            val pending = dao.pendingFiscalDigests(100)
            if (pending.isEmpty()) break
            for (row in pending) dao.setFiscalDigest(row.sequence, fiscalPayloadDigest(row.payload))
        }
        val dirty = dao.architectureProjectionDirty()
        if (dirty == false) return@withTransaction
        if (dirty == null) dao.setArchitectureProjectionState(ArchitectureProjectionState())
        installDirtyTracking()
        val source = snapshot()
        val archives = dao.getArchives()
        val receipts = dao.getReceipts()
        val observations = dao.getAllOutletPrices()
        val inventory = catalogUuidInventory(source, observations)
        val history = purchaseHistoryInventory(archives, receipts, dao.getReceiptLinks())
        val issues = sortedSetOf<String>()
        issues.addAll(history.issues)
        issues.addAll(inventory.unresolvedReferences)
        inventory.invalidKeys.forEach { issues.add("identity:invalid:$it") }
        inventory.missingCards.forEach { issues.add("identity:missing:$it") }
        inventory.collisions.values.flatten().forEach { issues.add("identity:collision:$it") }

        val persisted = dao.getIdentityMappings().associateBy { it.legacyKey }.toMutableMap()
        val occupied = persisted.values.associateBy { it.productUuid }.toMutableMap()
        val additions = mutableListOf<CatalogIdentityMapping>()
        val verified = mutableMapOf<String, String>()
        for ((key, uuid) in inventory.ids.toSortedMap()) {
            val value = uuid.toString()
            val old = persisted[key]
            val owner = occupied[value]
            if ((old != null && old.productUuid != value) || (owner != null && owner.legacyKey != key)) {
                issues.add("identity:reserved-conflict:$key")
                continue
            }
            if (old == null) {
                val row = CatalogIdentityMapping(key, value)
                additions.add(row)
                persisted[key] = row
                occupied[value] = row
            }
            verified[key] = value
        }
        dao.insertIdentityMappings(additions)
        val amounts = history.purchases.associateBy { it.archiveUid to it.index }
        val archiveFields = archives.associate { archive ->
            archive.uid to Triple(archive.names, archive.buyerIds, archive.counts)
        }
        fun project(archive: ArchivedList, kind: String, index: Int, raw: String): PurchaseProjection {
            val event = decodePurchaseEvent(raw)
            val key = event?.let { catalogProductReference(it.productId, it.customProductId).key }
            if (event == null) issues.add("purchase:${archive.uid}:$kind:$index:unreadable")
            return PurchaseProjection(archive.uid, kind, index, event?.id, key, key?.let(verified::get),
                event?.name ?: if (kind == "bought") archiveFields.getValue(archive.uid).first.getOrNull(index).orEmpty() else "",
                event?.buyer ?: if (kind == "bought") archiveFields.getValue(archive.uid).second.getOrNull(index).orEmpty() else "",
                event?.storeId.orEmpty(), event?.quantity ?: if (kind == "bought") archiveFields.getValue(archive.uid).third.getOrNull(index) else null,
                event?.weightGrams, event?.unitPrice,
                if (kind == "bought") amounts[archive.uid to index]?.paidKopecks else null,
                event?.boughtAt, raw)
        }
        val trips = archives.map { TripProjection(it.uid, it.completedAt, it.itemCount, it.tripMillis, it.visits) }
        val purchases = archives.flatMap { archive ->
            val raw = if (archive.purchaseEvents.isEmpty()) emptyList() else archive.purchaseEvents.split('\n')
            val bought = (0 until maxOf(archive.names.size, raw.size)).map { index ->
                project(archive, "bought", index, raw.getOrNull(index).orEmpty())
            }
            val remainder = when {
                archive.remainingEvents.startsWith("v1|") -> archive.remainingEvents.removePrefix("v1|")
                    .split('\n').filter { it.isNotBlank() }.mapIndexed { index, event -> project(archive, "remaining", index, event) }
                archive.remainingEvents.isNotBlank() -> listOf(project(archive, "remaining", 0, archive.remainingEvents))
                else -> emptyList()
            }
            bought + remainder
        }
        val fiscalLines = receipts.flatMap { receipt ->
            val document = runCatching { parseReceiptJson(receipt.json) }.getOrNull()
            if (document == null || document.key != receipt.key) {
                issues.add("receipt:${receipt.key}:unreadable-payload")
                emptyList()
            } else {
                val groups = linkedMapOf<List<Any>, Int>()
                document.lines.mapIndexed { index, line ->
                    val group = listOf(receiptNameKey(line.name), line.unit, line.price, line.barcode)
                    val grouped = groups.getOrPut(group) { groups.size }
                    FiscalLineProjection(receipt.key, index, grouped, line.name, line.unit,
                        line.amount.toPlainString(), line.price, line.sum, line.barcode)
                }
            }
        }
        val references = materializeCatalogReferences(source, dao.getAllItems(), purchases, observations, inventory, verified)
        references.filter { it.status !in setOf("mapped", "redirected", "historical-receipt") }
            .forEach { row ->
                issues.add("reference:${row.ownerType}:${row.ownerKey}:${row.role}:${row.status}")
            }
        val referenceDelta = snapshotRowDelta(dao.getCatalogReferences(), references) { Triple(it.ownerType, it.ownerKey, it.role) }
        val tripDelta = snapshotRowDelta(dao.getTripProjection(), trips) { it.uid }
        val purchaseDelta = snapshotRowDelta(dao.getPurchaseProjection(), purchases) { Triple(it.archiveUid, it.kind, it.lineIndex) }
        val fiscalDelta = snapshotRowDelta(dao.getFiscalLineProjection(), fiscalLines) { it.receiptKey to it.lineIndex }
        val issueDelta = snapshotRowDelta(dao.getArchitectureIssues(), issues.map { ArchitectureProjectionIssue(it) }) { it.issue }

        dao.deletePurchaseProjectionRows(purchaseDelta.removed)
        dao.deleteTripProjectionRows(tripDelta.removed)
        dao.deleteFiscalLineProjectionRows(fiscalDelta.removed)
        dao.deleteArchitectureIssuesRows(issueDelta.removed)
        dao.insertTripProjection(tripDelta.changed)
        dao.insertPurchaseProjection(purchaseDelta.changed)
        dao.insertFiscalLineProjection(fiscalDelta.changed)
        dao.insertArchitectureIssues(issueDelta.changed)
        dao.deleteCatalogReferences(referenceDelta.removed)
        dao.upsertCatalogReferences(referenceDelta.changed)
        dao.setArchitectureProjectionState(ArchitectureProjectionState(dirty = false))
    }
}
