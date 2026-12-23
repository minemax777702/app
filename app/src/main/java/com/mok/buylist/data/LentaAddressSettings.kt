package com.mok.buylist.data

import android.content.Context
import com.mok.buylist.sync.MutationClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

internal data class LentaAddressVersion(val address: String, val at: Long, val id: String) : Comparable<LentaAddressVersion> {
    override fun compareTo(other: LentaAddressVersion): Int =
        compareValuesBy(this, other, { it.at }, { it.id })
}

internal data class LentaAddressSelection(val account: String?, val address: String, val storeId: Long = 0L)

/** Persisted account-scoped settings shared by every catalog of that account. */
internal class LentaAddressSettings(context: Context) {
    private val prefs = context.getSharedPreferences("lenta_address_settings", Context.MODE_PRIVATE)
    private val legacy = context.getSharedPreferences("lenta_catalog", Context.MODE_PRIVATE)
    private val flows = mutableMapOf<String?, MutableStateFlow<String>>()
    private val storeFlows = mutableMapOf<String?, MutableStateFlow<Long>>()
    private val _current = MutableStateFlow(selection(null))
    val current = _current.asStateFlow()

    private fun prefix(account: String?) = account ?: "guest"

    private fun selectedStoreId(account: String?, address: String): Long {
        val key = prefix(account)
        return if (prefs.getString("${key}_store_address", null) == address)
            prefs.getLong("${key}_store_id", 0L).coerceAtLeast(0L) else 0L
    }

    private fun selection(account: String?): LentaAddressSelection {
        val address = read(account)?.address.orEmpty()
        return LentaAddressSelection(account, address, selectedStoreId(account, address))
    }

    @Synchronized fun storeIdFor(account: String?): StateFlow<Long> =
        storeFlows.getOrPut(account) { MutableStateFlow(selection(account).storeId) }.asStateFlow()

    @Synchronized fun storeIdForAddress(account: String?, address: String): Long =
        if (selection(account).address == address) selectedStoreId(account, address) else 0L

    @Synchronized fun saveStore(account: String?, raw: String, storeId: Long) {
        require(storeId > 0L) { "Укажите ID магазина Ленты" }
        val address = raw.trim().take(500)
        require(address.isNotBlank()) { "Укажите адрес магазина Ленты" }
        val key = prefix(account)
        check(prefs.edit().putString("${key}_store_address", address)
            .putLong("${key}_store_id", storeId).commit())
        save(account, address)
        storeFlows[account]?.value = storeId
        if (_current.value.account == account) _current.value = selection(account)
    }

    @Synchronized fun read(account: String?): LentaAddressVersion? {
        val key = prefix(account)
        if (prefs.contains("${key}_address")) return LentaAddressVersion(
            prefs.getString("${key}_address", "").orEmpty(),
            prefs.getLong("${key}_at", 0L), prefs.getString("${key}_id", "").orEmpty())
        if (account == null) {
            val old = legacy.getString("address", "").orEmpty().trim().take(500)
            if (old.isNotEmpty()) return LentaAddressVersion(old, 0L, "")
        }
        return null
    }

    @Synchronized fun addressFor(account: String?): StateFlow<String> =
        flows.getOrPut(account) { MutableStateFlow(read(account)?.address.orEmpty()) }.asStateFlow()

    private fun write(account: String?, value: LentaAddressVersion) {
        val key = prefix(account)
        check(prefs.edit().putString("${key}_address", value.address)
            .putLong("${key}_at",value.at).putString("${key}_id",value.id).commit())
        flows[account]?.value = value.address
        storeFlows[account]?.value = selectedStoreId(account, value.address)
        if (_current.value.account == account) _current.value = selection(account)
    }

    @Synchronized fun selectAccount(account: String?) {
        if (account != null && !prefs.contains("legacy_owner")) {
            // Transfer the original device preference only once. It is a fallback, never
            // a newer modification that overwrites an existing cloud preference.
            val old = read(null)
            if (read(account) == null && old != null && old.address.isNotBlank())
                write(account,LentaAddressVersion(old.address,0L,UUID.randomUUID().toString()))
            check(prefs.edit().putString("legacy_owner",account).commit())
        }
        _current.value = selection(account)
    }

    @Synchronized fun save(account: String?, raw: String) {
        val value = raw.trim().take(500)
        if (read(account)?.address.orEmpty() == value) return
        write(account,LentaAddressVersion(value,MutationClock.next(),UUID.randomUUID().toString()))
    }

    @Synchronized fun acceptRemote(account: String, remote: LentaAddressVersion) {
        MutationClock.observe(remote.at)
        val local = read(account)
        if (local == null || remote > local) write(account,remote)
    }
}
