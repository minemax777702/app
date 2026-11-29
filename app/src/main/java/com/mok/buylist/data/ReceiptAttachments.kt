package com.mok.buylist.data

import android.content.Context
import java.security.MessageDigest

/** Локальная копия чека изолирована по базе списка и аккаунту. */
internal class ReceiptAttachments(context: Context, namespace: String) {
    private val suffix = MessageDigest.getInstance("SHA-256").digest(namespace.toByteArray())
        .joinToString("") { "%02x".format(it) }
    private val prefs = context.getSharedPreferences("receipt-attachments-$suffix", Context.MODE_PRIVATE)

    fun read(uid: String): ReceiptDocument? = prefs.getString(uid, null)?.let(::parseReceiptJson)

    @Synchronized fun attach(uid: String, receipt: ReceiptDocument): String? {
        val previous = read(uid)
        if (previous != null && previous.key != receipt.key) return "К этому походу уже прикреплён другой чек"
        if (prefs.all.any { (key, value) -> key != uid && value is String &&
                runCatching { parseReceiptJson(value).key == receipt.key }.getOrDefault(false) })
            return "Этот чек уже прикреплён к другому походу"
        return if (prefs.edit().putString(uid, receipt.sanitizedJson()).commit()) null else "Не удалось сохранить чек"
    }

    fun remove(uid: String): Boolean = prefs.edit().remove(uid).commit()
}
