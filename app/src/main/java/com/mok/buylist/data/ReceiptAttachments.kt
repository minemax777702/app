package com.mok.buylist.data

import android.content.Context
import java.security.MessageDigest

/** Локальная копия чека изолирована по базе списка и аккаунту. */
internal class ReceiptAttachments(context: Context, namespace: String) {
    private val suffix = MessageDigest.getInstance("SHA-256").digest(namespace.toByteArray())
        .joinToString("") { "%02x".format(it) }
    private val prefs = context.getSharedPreferences("receipt-attachments-$suffix", Context.MODE_PRIVATE)

    fun read(uid: String): ReceiptDocument? = prefs.getString(uid, null)?.let(::parseReceiptJson)

    fun archiveFor(receipt: ReceiptDocument): String? = prefs.all.entries.firstOrNull { (key, value) ->
        !key.startsWith("links:") && value is String && runCatching { parseReceiptJson(value).key == receipt.key }.getOrDefault(false)
    }?.key

    @Synchronized fun attach(uid: String, receipt: ReceiptDocument): String? {
        val previous = read(uid)
        if (previous != null && previous.key != receipt.key) return "К этому походу уже прикреплён другой чек"
        if (prefs.all.any { (key, value) -> key != uid && value is String &&
                runCatching { parseReceiptJson(value).key == receipt.key }.getOrDefault(false) })
            return "Этот чек уже прикреплён к другому походу"
        return if (prefs.edit().putString(uid, receipt.sanitizedJson()).commit()) null else "Не удалось сохранить чек"
    }

    fun links(uid: String, receipt: ReceiptDocument): Map<Int, String> =
        prefs.getString("links:$uid:${receipt.key}", null)?.split("\n").orEmpty().mapNotNull { row ->
            val pair = row.split("=", limit = 2)
            if (pair.size == 2) pair[0].toIntOrNull()?.let { it to pair[1] } else null
        }.toMap()

    @Synchronized fun link(uid: String, receipt: ReceiptDocument, index: Int, key: String): Boolean {
        if (read(uid)?.key != receipt.key || index !in receiptLines(receipt).indices) return false
        val current = links(uid, receipt).filterValues { key.isEmpty() || it != key } + (index to key)
        return prefs.edit().putString("links:$uid:${receipt.key}", current.entries.joinToString("\n") { "${it.key}=${it.value}" }).commit()
    }

    fun remove(uid: String): Boolean {
        val edit = prefs.edit().remove(uid)
        prefs.all.keys.filter { it.startsWith("links:$uid:") }.forEach { edit.remove(it) }
        return edit.commit()
    }
}
