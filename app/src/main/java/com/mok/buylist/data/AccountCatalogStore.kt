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

/** Durable account-scoped catalog authority during the transition.
 * Only metadata is admitted; guest data, list receipts, users, purchases
 * and address-specific offers never enter this database. Legacy list files
 * remain readable as projections until the final schema migration.
 */
internal class AccountCatalogStore(private val context: Context) {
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
            val db = AppDatabase.create(context, name)
            try {
                val repository = ShoppingRepository(context, db, UserProfile(context, "profile-$name"), accountId = account)
                val outbox = ListChangeOutbox(db, account, "account-catalog")
                if (trackCatalog) outbox.enable()
                action(repository, outbox, db)
            } finally {
                db.close()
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
