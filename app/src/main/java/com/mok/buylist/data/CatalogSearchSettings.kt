package com.mok.buylist.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal enum class CatalogSearchSource(val label: String) {
    LENTA("Лента"), MAGNIT("Магнит"), ALL("Все магазины"), LOCAL("Только каталог")
}

internal data class CatalogSearchOptions(
    val primary: CatalogSearchSource = CatalogSearchSource.LENTA,
    val lentaEnabled: Boolean = true,
    val magnitEnabled: Boolean = true,
    val allStores: Boolean = false,
    val comparePrices: Boolean = false,
    val magnitStoreCode: String = MAGNIT_STORE_CODE,
    val magnitStoreAddress: String = MAGNIT_DEFAULT_ADDRESS,
) {
    fun sources(): List<CatalogSearchSource> = buildList {
        if (lentaEnabled) add(CatalogSearchSource.LENTA)
        if (magnitEnabled) add(CatalogSearchSource.MAGNIT)
        if (lentaEnabled && magnitEnabled) add(CatalogSearchSource.ALL)
        add(CatalogSearchSource.LOCAL)
    }

    fun defaultSource(): CatalogSearchSource {
        val available = sources()
        return when {
            allStores && CatalogSearchSource.ALL in available -> CatalogSearchSource.ALL
            primary in available -> primary
            else -> available.first()
        }
    }

    fun usesLenta(source: CatalogSearchSource): Boolean =
        lentaEnabled && (source == CatalogSearchSource.LENTA || source == CatalogSearchSource.ALL)

    fun usesMagnit(source: CatalogSearchSource): Boolean =
        magnitEnabled && (source == CatalogSearchSource.MAGNIT || source == CatalogSearchSource.ALL)
}

/** Account-scoped preferences on this device. No shared-catalog mutation. */
internal class CatalogSearchSettings(context: Context) {
    private val prefs = context.getSharedPreferences("catalog_search_settings", Context.MODE_PRIVATE)
    private val flows = mutableMapOf<String?, MutableStateFlow<CatalogSearchOptions>>()
    private fun prefix(account: String?) = (account ?: "guest") + "_"
    private fun read(account: String?): CatalogSearchOptions {
        val key = prefix(account)
        val primary = prefs.getString(key + "primary", null)?.let { raw ->
            CatalogSearchSource.entries.firstOrNull { it.name == raw }
        } ?: CatalogSearchSource.LENTA
        return CatalogSearchOptions(primary = primary,
            lentaEnabled = prefs.getBoolean(key + "lenta", true),
            magnitEnabled = prefs.getBoolean(key + "magnit", true),
            allStores = prefs.getBoolean(key + "all", false),
            comparePrices = prefs.getBoolean(key + "compare", false),
            magnitStoreCode = prefs.getString(key + "magnit_store_code", MAGNIT_STORE_CODE)?.takeIf(::isMagnitStoreCode) ?: MAGNIT_STORE_CODE,
            magnitStoreAddress = prefs.getString(key + "magnit_store_address", MAGNIT_DEFAULT_ADDRESS).orEmpty())
    }

    @Synchronized fun forAccount(account: String?): StateFlow<CatalogSearchOptions> =
        flows.getOrPut(account) { MutableStateFlow(read(account)) }

    @Synchronized fun save(account: String?, value: CatalogSearchOptions) {
        val key = prefix(account)
        prefs.edit().putString(key + "primary", value.primary.name)
            .putBoolean(key + "lenta", value.lentaEnabled)
            .putBoolean(key + "magnit", value.magnitEnabled)
            .putBoolean(key + "all", value.allStores)
            .putBoolean(key + "compare", value.comparePrices)
            .putString(key + "magnit_store_code", value.magnitStoreCode)
            .putString(key + "magnit_store_address", value.magnitStoreAddress).apply()
        flows.getOrPut(account) { MutableStateFlow(value) }.value = value
    }
}
