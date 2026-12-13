package com.mok.buylist.data

import android.content.Context
import androidx.room.withTransaction
import com.mok.buylist.sync.CatalogCardProtection
import com.mok.buylist.sync.SharedCatalog
import com.mok.buylist.sync.Snapshot
import com.mok.buylist.sync.SyncTomb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.MessageDigest

internal data class AccountOutletBatch(val pending: List<OutletPriceObservation>,
    val alreadyConfirmed: List<OutletPriceObservation>, val offset: Int)

/** Durable account-scoped catalog authority during the transition.
 * Only metadata is admitted; guest data, list receipts, users, purchases
 * and address-specific offers never enter this database. Legacy list files
 * remain readable as projections until the final schema migration.
 */
internal class AccountCatalogStore(private val context: Context,
    private val sharedDatabase: ((String) -> AppDatabase)? = null) {
    private val lock = Mutex()

    companion object {
        internal fun databaseName(account: String): String {
            require(account.isNotBlank())
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(account.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
            return "account-catalog-$digest.db"
        }
    }

    private suspend fun <T> withDatabase(account: String, trackCatalog: Boolean = true,
        action: suspend (ShoppingRepository, ListChangeOutbox, AppDatabase) -> T): T = lock.withLock {
        withContext(Dispatchers.IO) {
            val name = databaseName(account)
            val db = sharedDatabase?.invoke(account) ?: AppDatabase.create(context, name)
            try {
                val repository = ShoppingRepository(context, db, UserProfile(context, "profile-$name"), accountId = account)
                val outbox = ListChangeOutbox(db, account, "account-catalog")
                if (trackCatalog) outbox.enable()
                action(repository, outbox, db)
            } finally {
                if (sharedDatabase == null) db.close()
            }
        }
    }

    suspend fun merge(account: String, snapshots: List<Snapshot>,
        protection: CatalogCardProtection = CatalogCardProtection(),
        serverRedirects: List<SyncTomb> = emptyList()): Snapshot =
        capture(account, snapshots, protection, serverRedirects).snapshot

    /** Каталог и граница очереди читаются в одной транзакции.
     * Изменения, появившиеся после отправки, не подтверждаются старым ответом.
     */
    suspend fun capture(account: String, snapshots: List<Snapshot>,
        protection: CatalogCardProtection = CatalogCardProtection(),
        serverRedirects: List<SyncTomb> = emptyList()): ListSyncEnvelope =
        withDatabase(account) { repository, outbox, _ ->
            outbox.capture {
                fun protect(snapshot: Snapshot) = withServerCatalogRedirects(SharedCatalog.only(snapshot), serverRedirects)
                val previous = repository.exportSharedCatalog()
                val merged = snapshots.fold(SharedCatalog.merge(Snapshot(), protect(previous))) { result, source ->
                    SharedCatalog.merge(result, protect(source))
                }
                val result = protect(protection.apply(merged))
                if (result != previous) repository.replaceAccountCatalog(result)
                result
            }
        }

    suspend fun acknowledge(account: String, revision: Long, watermark: Long) =
        withDatabase(account) { _, outbox, _ -> outbox.acknowledge(revision, watermark) }

    /** Collect unsent provider evidence in the account's durable queue before
     * networking. An already acknowledged row cannot become pending again. */
    suspend fun captureOutletPrices(account: String, candidates: List<OutletPriceObservation>,
        offset: Int = 0): AccountOutletBatch =
        withDatabase(account, trackCatalog = false) { _, _, db ->
            db.withTransaction {
                val dao = db.shoppingDao()
                val unique = candidates.distinctBy { it.observationKey() }
                for (row in unique) dao.insertOutletPrice(row.copy(synced = false))
                val confirmed = unique.mapNotNull { row ->
                    dao.getOutletObservation(row.provider, row.outletId, row.productKey, row.observedAt)
                        ?.takeIf { it.synced }
                }
                var start = offset.coerceAtLeast(0)
                var pending = dao.pendingOutletPrices(200, start)
                if (pending.isEmpty() && start != 0) {
                    start = 0
                    pending = dao.pendingOutletPrices(200, start)
                }
                AccountOutletBatch(pending, confirmed, start)
            }
        }

    /** Preserve old history and pending observations before reducing a list
     * projection. Only identical stored evidence is safe to remove locally. */
    suspend fun importOutletHistory(account: String, rows: List<OutletPriceObservation>): List<OutletPriceObservation> {
        if (rows.isEmpty()) return emptyList()
        return withDatabase(account, trackCatalog = false) { _, _, db ->
            db.withTransaction {
                val dao = db.shoppingDao()
                val covered = mutableListOf<OutletPriceObservation>()
                for (row in rows) {
                    dao.insertOutletPrice(row)
                    val stored = checkNotNull(dao.getOutletObservation(row.provider, row.outletId,
                        row.productKey, row.observedAt))
                    if (stored.copy(synced = row.synced) != row) continue
                    if (row.synced && !stored.synced) dao.upsertOutletPrices(listOf(row))
                    covered.add(row)
                }
                covered
            }
        }
    }

    /** Latest prices only; the full history stays in the account ledger. */
    suspend fun latestOutletPrices(account: String, scopes: Set<Pair<String, String>>): List<OutletPriceObservation> =
        withDatabase(account, trackCatalog = false) { _, _, db ->
            db.withTransaction {
                scopes.flatMap { (provider, outlet) ->
                    latestOutletObservations(db.shoppingDao().getOutletPrices(provider, outlet), provider, outlet)
                }
            }
        }

    suspend fun confirmOutletPrices(account: String, rows: List<OutletPriceObservation>) {
        if (rows.isEmpty()) return
        withDatabase(account, trackCatalog = false) { _, _, db ->
            db.withTransaction {
                db.shoppingDao().upsertOutletPrices(rows.distinctBy { it.observationKey() }.map { it.copy(synced = true) })
            }
        }
    }

    /** Move old per-list retry state into the account ledger without resetting
     * an attempt already made by another workspace. */
    suspend fun importNormalization(account: String, jobs: List<NormalizationJob>) {
        if (jobs.isEmpty()) return
        withDatabase(account, trackCatalog = false) { _, _, db ->
            db.withTransaction {
                val dao = db.shoppingDao()
                for (job in jobs) {
                    val previous = dao.getNormalizationJob(job.jobKey)
                    if (previous == null || job.updatedAt > previous.updatedAt ||
                        (job.updatedAt == previous.updatedAt && job.nextAt > previous.nextAt)) {
                        dao.upsertNormalizationJob(job)
                    }
                }
            }
        }
    }

    /** Claim at most one candidate for the entire account. Selection and
     * reservation of the provider throttle are a single Room transaction. */
    suspend fun claimNormalization(account: String, candidates: List<NormalizationCandidate>, now: Long): String? {
        if (candidates.isEmpty()) return null
        return withDatabase(account, trackCatalog = false) { _, _, db ->
            db.withTransaction {
                val queue = ReceiptNormalizationQueue(context, databaseName(account), db)
                queue.prune(now)
                candidates.firstOrNull { queue.begin(it.key, now, it.scopeKey) }?.key
            }
        }
    }

    suspend fun completeNormalization(account: String, key: String, now: Long) =
        withDatabase(account, trackCatalog = false) { _, _, db ->
            ReceiptNormalizationQueue(context, databaseName(account), db).markCompleted(key, now)
        }
}
