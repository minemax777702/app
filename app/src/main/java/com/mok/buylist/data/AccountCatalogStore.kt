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

    suspend fun merge(account: String, snapshots: List<Snapshot>,
        protection: CatalogCardProtection = CatalogCardProtection(),
        serverRedirects: List<SyncTomb> = emptyList()): Snapshot = lock.withLock {
        withContext(Dispatchers.IO) {
            val name = databaseName(account)
            val db = AppDatabase.create(context, name)
            try {
                val repository = ShoppingRepository(context, db, UserProfile(context, "profile-$name"), accountId = account)
                db.withTransaction {
                    fun protect(snapshot: Snapshot) = withServerCatalogRedirects(SharedCatalog.only(snapshot), serverRedirects)
                    val previous = repository.exportSharedCatalog()
                    val merged = snapshots.fold(SharedCatalog.merge(Snapshot(), protect(previous))) { result, source ->
                        SharedCatalog.merge(result, protect(source))
                    }
                    val result = protect(protection.apply(merged))
                    if (result != previous) repository.replaceAccountCatalog(result)
                    result
                }
            } finally {
                db.close()
            }
        }
    }
}
