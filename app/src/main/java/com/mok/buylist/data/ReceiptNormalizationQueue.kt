package com.mok.buylist.data

import android.content.Context
import java.security.MessageDigest

internal const val NORMALIZATION_MAX_RETRY_MS = 6L * 60 * 60 * 1000
private const val NORMALIZATION_RETENTION_MS = 30L * 24 * 60 * 60 * 1000

/** Use the entire revision and provider scope without storing a personal address. */
internal fun receiptNormalizationKey(product: CustomProduct, provider: String, scope: String): String =
    sha256(listOf(product.id, product.updatedAt.toString(), provider, scope).joinToString("\u0000"))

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

/** Transitional durable job ledger; separate from snapshots and catalog sync. */
internal class ReceiptNormalizationQueue(context: Context, namespace: String) {
    private val prefs = context.getSharedPreferences("receipt-normalization-" + sha256(namespace), Context.MODE_PRIVATE)

    private fun read(key: String) = ReceiptNormalizationAttempt.decode(prefs.getString(key, null))

    fun isDue(key: String, now: Long): Boolean = read(key)?.due(now) ?: true

    fun begin(key: String, now: Long): Boolean = synchronized(prefs) {
        val previous = read(key) ?: ReceiptNormalizationAttempt(0, now, now)
        if (!previous.due(now)) return@synchronized false
        prefs.edit().putString(key, previous.retry(now).encode()).commit()
    }

    fun markCompleted(key: String, now: Long) = synchronized(prefs) {
        val previous = read(key) ?: ReceiptNormalizationAttempt(0, now, now)
        prefs.edit().putString(key, previous.completed(now).encode()).commit()
    }

    fun prune(now: Long) = synchronized(prefs) {
        val expired = prefs.all.filter { (_, value) ->
            val state = ReceiptNormalizationAttempt.decode(value as? String)
            state == null || (now >= state.updatedAt && now - state.updatedAt > NORMALIZATION_RETENTION_MS)
        }
        if (expired.isNotEmpty()) {
            val edit = prefs.edit()
            expired.keys.forEach { edit.remove(it) }
            edit.apply()
        }
    }
}
