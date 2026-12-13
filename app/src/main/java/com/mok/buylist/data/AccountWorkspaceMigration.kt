package com.mok.buylist.data

import android.content.Context
import androidx.room.withTransaction
import com.mok.buylist.sync.CatalogCardProtection
import com.mok.buylist.sync.SharedCatalog
import com.mok.buylist.sync.Snapshot
import com.mok.buylist.sync.SyncTomb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * One-way, transactional import from the old list database into a scoped
 * account database. The source database and its WAL remain untouched, so an
 * interrupted import or a failed verification never destroys the old data.
 * The committed list outbox scope is the durable import marker.
 */
internal object AccountWorkspaceMigration {
    private data class Legacy(
        val catalog: Snapshot,
        val items: List<ShoppingItem>,
        val archives: List<ArchivedList>,
        val receipts: List<StoredReceipt>,
        val links: List<StoredReceiptLink>,
        val users: List<AppUser>,
        val tombs: List<Tombstone>,
        val revisions: List<HistoryRevision>,
        val identities: List<CatalogIdentityMapping>,
        val observations: List<OutletPriceObservation>,
        val jobs: List<NormalizationJob>,
        val evidence: List<NormalizationEvidence>,
    )

    suspend fun importIfNeeded(context: Context, target: AppDatabase, account: String, listId: String,
        legacyName: String, address: String, protection: CatalogCardProtection = CatalogCardProtection(),
        redirects: List<SyncTomb> = emptyList()) {
        require(account.isNotBlank() && listId.isNotBlank())
        val privateDao = target.shoppingDao(listId)
        privateDao.getListOutboxScope()?.let {
            check(it.accountId == account && it.listId == listId)
            return
        }
        val source = readLegacy(context, account, listId, legacyName)
        target.withTransaction {
            privateDao.getListOutboxScope()?.let {
                check(it.accountId == account && it.listId == listId)
                return@withTransaction
            }
            val catalogDao = target.shoppingDao()
            ListChangeOutbox(target, account, "account-catalog").enable()
            if (source != null) {
                check(privateDao.getAllItems().isEmpty() && privateDao.getArchives().isEmpty() &&
                    privateDao.getReceipts().isEmpty() && privateDao.getReceiptLinks().isEmpty() &&
                    privateDao.getUsers().isEmpty() && privateDao.getAllHistoryRevisions().isEmpty() &&
                    privateDao.getTombstones().none { it.kind != 5 }) { "Unmarked account list contains data" }
                val repository = ShoppingRepository(context, target,
                    UserProfile(context, "account-catalog-migration"), accountId = account)
                val existing = repository.exportSyncSnapshot()
                val canonical = withServerCatalogRedirects(protection.apply(SharedCatalog.merge(
                    withServerCatalogRedirects(SharedCatalog.only(existing), redirects),
                    withServerCatalogRedirects(SharedCatalog.only(source.catalog), redirects))), redirects)
                val localContext = mergeLocalContext(canonical, existing, source.catalog, address)
                repository.replaceAccountCatalog(canonical, localContext)

                // Preserve exact raw archive/fiscal rows and append-only history.
                // Numeric archive IDs and history sequences are local storage IDs;
                // stable archive UIDs and all receipt/purchase IDs are unchanged.
                privateDao.insertHistoryRevisions(source.revisions.map { it.copy(sequence = 0) })
                source.items.forEach { privateDao.insertItem(it) }
                source.archives.forEach { privateDao.insertArchived(it.copy(id = 0)) }
                privateDao.upsertReceipts(source.receipts)
                privateDao.upsertReceiptLinks(source.links)
                privateDao.insertUsers(source.users)
                privateDao.upsertTombstones(source.tombs.filter { it.kind != 5 })

                for (identity in source.identities) {
                    val prior = catalogDao.findCatalogIdentityByKey(identity.legacyKey)
                    val owner = catalogDao.findCatalogIdentityByUuid(identity.productUuid)
                    check((prior == null || prior == identity) && (owner == null || owner == identity)) {
                        "Conflicting historical identity reservation"
                    }
                    if (prior == null) catalogDao.insertIdentityMappings(listOf(identity))
                }
                for (row in source.observations) {
                    catalogDao.insertOutletPrice(row)
                    val existingRow = checkNotNull(catalogDao.getOutletObservation(row.provider,
                        row.outletId, row.productKey, row.observedAt))
                    if (existingRow.copy(synced = row.synced) == row && row.synced && !existingRow.synced)
                        catalogDao.upsertOutletPrices(listOf(row))
                    else check(existingRow.copy(synced = row.synced) == row || existingRow.synced) {
                        "Conflicting unsent outlet observation"
                    }
                }
                for (job in source.jobs) {
                    val prior = catalogDao.getNormalizationJob(job.jobKey)
                    if (prior == null || job.updatedAt > prior.updatedAt ||
                        job.updatedAt == prior.updatedAt && job.nextAt > prior.nextAt)
                        catalogDao.upsertNormalizationJob(job)
                }
                for (row in source.evidence) {
                    val prior = catalogDao.getNormalizationEvidence(row.jobKey)
                    if (prior == null || row.checkedAt > prior.checkedAt)
                        catalogDao.upsertNormalizationEvidence(row)
                }
                check(privateDao.getAllItems().toSet() == source.items.toSet())
                check(privateDao.getArchives().map { it.copy(id = 0) }.toSet() ==
                    source.archives.map { it.copy(id = 0) }.toSet())
                check(privateDao.getReceipts().toSet() == source.receipts.toSet())
                check(privateDao.getReceiptLinks().toSet() == source.links.toSet())
                check(privateDao.getUsers().toSet() == source.users.toSet())
                check(privateDao.getTombstones().filter { it.kind != 5 }.toSet() ==
                    source.tombs.filter { it.kind != 5 }.toSet())
            }
            // A new bootstrap sequence covers every imported pending mutation.
            // Old watermarks cannot acknowledge any row of the new scoped queue.
            ListChangeOutbox(target, account, listId, listId).enable()
        }
    }

    private suspend fun readLegacy(context: Context, account: String, listId: String, name: String): Legacy? =
        withContext(Dispatchers.IO) {
            val original = context.getDatabasePath(name)
            if (!original.isFile) return@withContext null
            val temporaryName = "a07-import-${UUID.randomUUID()}.db"
            val temporary = context.getDatabasePath(temporaryName)
            temporary.parentFile?.mkdirs()
            var database: AppDatabase? = null
            try {
                original.copyTo(temporary)
                val wal = java.io.File(original.path + "-wal")
                if (wal.isFile) wal.copyTo(java.io.File(temporary.path + "-wal"))
                val journal = java.io.File(original.path + "-journal")
                if (journal.isFile) journal.copyTo(java.io.File(temporary.path + "-journal"))
                val opened = AppDatabase.create(context, temporaryName)
                database = opened
                opened.withTransaction {
                    val dao = opened.shoppingDao()
                    dao.getListOutboxScope()?.let {
                        check(it.accountId == account && it.listId == listId) { "Legacy workspace owner mismatch" }
                    }
                    val catalog = Snapshot(products = dao.getLentaProducts(),
                        productBarcodes = dao.getProductBarcodes(), customProducts = dao.getCustomProducts(),
                        stores = dao.getStores(), customProductBarcodes = dao.getCustomProductBarcodes(),
                        storeProducts = dao.getStoreProducts(), tombs = dao.getTombstones().filter { it.kind == 5 }
                            .map { SyncTomb(com.mok.buylist.sync.TombKind.PRODUCT, it.target, it.deletedAt) })
                    Legacy(catalog, dao.getAllItems(), dao.getArchives(), dao.getReceipts(), dao.getReceiptLinks(),
                        dao.getUsers(), dao.getTombstones(), dao.getAllHistoryRevisions(), dao.getIdentityMappings(),
                        dao.getAllOutletPrices(), dao.getNormalizationJobs(), dao.getAllNormalizationEvidence())
                }
            } finally {
                database?.close()
                context.deleteDatabase(temporaryName)
            }
        }

    private fun mergeLocalContext(canonical: Snapshot, existing: Snapshot, incoming: Snapshot,
        selectedAddress: String): Snapshot {
        val candidates = (existing.products + incoming.products).groupBy { it.id }
        return Snapshot(products = canonical.products.mapNotNull { card ->
            candidates[card.id].orEmpty().filter {
                it.isWeighted == card.isWeighted && it.address.isNotBlank() && it.storeId > 0 &&
                    it.channel == "locc" && it.fetchedAt > 0
            }.maxWithOrNull(compareBy<StoredLentaProduct> { it.address == selectedAddress }
                .thenBy { it.fetchedAt }.thenBy { it.updatedAt })
        })
    }
}
