package com.mok.buylist.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal enum class CatalogSearchSource(val label: String) {
    LENTA("Лента"), MAGNIT("Магнит"), PEREKRESTOK("Перекрёсток"), ALL("Все магазины"), LOCAL("Только каталог")
}

internal data class CatalogSearchOptions(
    val primary: CatalogSearchSource = CatalogSearchSource.LENTA,
    val lentaEnabled: Boolean = true,
    val magnitEnabled: Boolean = true,
    val allStores: Boolean = false,
    val comparePrices: Boolean = false,
    val perekrestokEnabled: Boolean = false,
) {
    fun sources(): List<CatalogSearchSource> = buildList {
        if (lentaEnabled) add(CatalogSearchSource.LENTA)
        if (magnitEnabled) add(CatalogSearchSource.MAGNIT)
        if (perekrestokEnabled) add(CatalogSearchSource.PEREKRESTOK)
        if (listOf(lentaEnabled, magnitEnabled, perekrestokEnabled).count { it } >= 2) add(CatalogSearchSource.ALL)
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
    fun usesPerekrestok(source: CatalogSearchSource): Boolean =
        perekrestokEnabled && (source == CatalogSearchSource.PEREKRESTOK || source == CatalogSearchSource.ALL)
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
            perekrestokEnabled = prefs.getBoolean(key + "perekrestok", false))
    }

    @Synchronized fun forAccount(account: String?): StateFlow<CatalogSearchOptions> =
        flows.getOrPut(account) { MutableStateFlow(read(account)) }

    @Synchronized fun save(account: String?, value: CatalogSearchOptions) {
        val key = prefix(account)
        prefs.edit().putString(key + "primary", value.primary.name)
            .putBoolean(key + "lenta", value.lentaEnabled)
            .putBoolean(key + "magnit", value.magnitEnabled)
            .putBoolean(key + "perekrestok", value.perekrestokEnabled)
            .putBoolean(key + "all", value.allStores)
            .putBoolean(key + "compare", value.comparePrices).apply()
        flows.getOrPut(account) { MutableStateFlow(value) }.value = value
    }
}
