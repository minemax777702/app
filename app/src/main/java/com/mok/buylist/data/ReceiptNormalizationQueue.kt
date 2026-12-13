package com.mok.buylist.data

import android.content.Context
import androidx.room.withTransaction
import java.security.MessageDigest

internal data class NormalizationCandidate(val key: String, val scopeKey: String)

internal const val NORMALIZATION_MAX_RETRY_MS = 6L * 60 * 60 * 1000
internal const val NORMALIZATION_SCOPE_INTERVAL_MS = 60_000L
private const val NORMALIZATION_RETENTION_MS = 30L * 24 * 60 * 60 * 1000

/** Use the entire revision and provider scope without storing a personal address. */
internal fun receiptNormalizationKey(product: CustomProduct, provider: String, scope: String): String =
    sha256(listOf(product.id, product.updatedAt.toString(), provider, scope).joinToString("\u0000"))

/** A separate durable throttle for every provider and selected outlet.
 * This is not a product attempt and does not store a raw address. */
internal fun receiptNormalizationScopeKey(provider: String, scope: String): String =
    "scope:" + sha256(listOf(provider, scope).joinToString("\u0000"))

private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

internal data class ReceiptNormalizationAttempt(val failures: Int, val nextAt: Long, val updatedAt: Long) {
    fun due(now: Long): Boolean = now < updatedAt || now >= nextAt

    fun retry(now: Long): ReceiptNormalizationAttempt {
        val count = (failures.coerceIn(0, 12) + 1).coerceAtMost(12)
        val delay = (60_000L shl (count - 1)).coerceAtMost(NORMALIZATION_MAX_RETRY_MS)
        return ReceiptNormalizationAttempt(count, now + delay, now)
    }

    fun completed(now: Long): ReceiptNormalizationAttempt =
        ReceiptNormalizationAttempt(0, now + NORMALIZATION_MAX_RETRY_MS, now)

    fun encode(): String = "$failures:$nextAt:$updatedAt"

    companion object {
        fun decode(raw: String?): ReceiptNormalizationAttempt? {
            val fields = raw?.split(':') ?: return null
            if (fields.size != 3) return null
            val failures = fields[0].toIntOrNull()?.takeIf { it in 0..12 } ?: return null
            val nextAt = fields[1].toLongOrNull() ?: return null
            val updatedAt = fields[2].toLongOrNull()?.takeIf { it >= 0 } ?: return null
            if (nextAt < updatedAt || nextAt - updatedAt > NORMALIZATION_MAX_RETRY_MS) return null
            return ReceiptNormalizationAttempt(failures, nextAt, updatedAt)
        }
    }
}

/** Persistent per-workspace Room ledger. Legacy preferences are copied once,
 * without overwriting an attempt already recorded in Room.
 */
internal class ReceiptNormalizationQueue(context: Context, namespace: String, private val db: AppDatabase) {
    private val prefs = context.getSharedPreferences("receipt-normalization-" + sha256(namespace), Context.MODE_PRIVATE)
    private val dao = db.shoppingDao()

    suspend fun importLegacy() {
        if (prefs.getBoolean("room-imported-v29", false)) return
        val legacy = prefs.all
        val rows = legacy.mapNotNull { (key, value) ->
            ReceiptNormalizationAttempt.decode(value as? String)?.let { NormalizationJob(key, it.failures, it.nextAt, it.updatedAt) }
        }
        db.withTransaction { dao.importNormalizationJobs(rows) }
        // Keep the old values available to a rollback reader.
        check(prefs.edit().putBoolean("room-imported-v29", true).commit())
    }

    suspend fun isDue(key: String, now: Long): Boolean =
        dao.getNormalizationJob(key)?.attempt()?.due(now) ?: true

    suspend fun begin(key: String, now: Long, scopeKey: String? = null): Boolean = db.withTransaction {
        val previous = dao.getNormalizationJob(key)?.attempt() ?: ReceiptNormalizationAttempt(0, now, now)
        if (!previous.due(now) || (scopeKey != null && !isDue(scopeKey, now))) return@withTransaction false
        val next = previous.retry(now)
        dao.upsertNormalizationJob(NormalizationJob(key, next.failures, next.nextAt, next.updatedAt))
        if (scopeKey != null) dao.upsertNormalizationJob(
            NormalizationJob(scopeKey, 0, now + NORMALIZATION_SCOPE_INTERVAL_MS, now))
        true
    }

    suspend fun markCompleted(key: String, now: Long) = db.withTransaction {
        val previous = dao.getNormalizationJob(key)?.attempt() ?: ReceiptNormalizationAttempt(0, now, now)
        val next = previous.completed(now)
        dao.upsertNormalizationJob(NormalizationJob(key, next.failures, next.nextAt, next.updatedAt))
    }

    suspend fun prune(now: Long) = db.withTransaction {
        dao.pruneNormalizationJobs(now - NORMALIZATION_RETENTION_MS, now)
    }
}
