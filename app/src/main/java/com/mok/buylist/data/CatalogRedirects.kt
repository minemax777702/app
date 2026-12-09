package com.mok.buylist.data

import com.mok.buylist.sync.Snapshot
import com.mok.buylist.sync.SyncTomb
import com.mok.buylist.sync.TombKind

/**
 * Reserved nonnumeric PRODUCT tombstone keys. The existing codec preserves them
 * even on older clients; only current clients understand and enforce redirects.
 */
private const val REDIRECT_PREFIX = "catalog-redirect:"
internal fun catalogRedirect(source: String, target: String, at: Long): SyncTomb {
    require(source != target && source.isNotBlank() && target.isNotBlank() && '>' !in source && '>' !in target)
    return SyncTomb(TombKind.PRODUCT, "$REDIRECT_PREFIX$source>$target", at)
}

internal fun catalogRedirects(tombs: List<SyncTomb>): Map<String, String> {
    val edges = tombs.filter { it.kind == TombKind.PRODUCT && it.key.startsWith(REDIRECT_PREFIX) }
        .mapNotNull { tomb ->
            val parts = tomb.key.removePrefix(REDIRECT_PREFIX).split('>')
            if (parts.size == 2 && parts[0] != parts[1] && parts.all { it.isNotBlank() } &&
                ((parts[0].startsWith("custom:") && (parts[1].startsWith("custom:") || parts[1].startsWith("lenta:"))) ||
                    parts.all { it.startsWith("store:") }))
                Triple(parts[0], parts[1], tomb.at) else null
        }.groupBy { it.first }.mapValues { (_, rows) ->
            // Concurrent contradictory redirects must not silently choose another identity.
            rows.map { it.second }.distinct().singleOrNull()
        }.filterValues { it != null }.mapValues { it.value!! }
    return edges.keys.mapNotNull { source ->
        val visited = hashSetOf(source)
        var current = edges.getValue(source)
        while (current in edges) {
            if (!visited.add(current)) return@mapNotNull null
            current = edges.getValue(current)
        }
        if (current in visited) null else source to current
    }.toMap()
}

internal fun enforceCatalogRedirects(snapshot: Snapshot): Snapshot {
    val redirects = catalogRedirects(snapshot.tombs)
    if (redirects.isEmpty()) return snapshot
    val productSources = redirects.keys.filter { it.startsWith("custom:") }.mapTo(HashSet()) { it.removePrefix("custom:") }
    val storeSources = redirects.keys.filter { it.startsWith("store:") }.mapTo(HashSet()) { it.removePrefix("store:") }
    return snapshot.copy(
        customProducts = snapshot.customProducts.map { if (it.id in productSources) it.copy(deleted = true) else it },
        customProductBarcodes = snapshot.customProductBarcodes.filterNot { it.productId in productSources },
        stores = snapshot.stores.map { if (it.id in storeSources) it.copy(deleted = true) else it },
        storeProducts = snapshot.storeProducts.map {
            if (it.storeId in storeSources || it.productKey in redirects && it.productKey.startsWith("custom:"))
                it.copy(deleted = true) else it
        },
    )
}

/** The protected server ledger overrides competing client markers for known sources.
 * Preserve legacy markers until they have been explicitly migrated by an administrator.
 * Apply before each merge so contradictory local edges cannot defeat the server edge.
 */
internal fun withServerCatalogRedirects(snapshot: Snapshot, server: List<SyncTomb>): Snapshot {
    if (server.isEmpty()) return snapshot
    fun source(tomb: SyncTomb): String? =
        if (tomb.kind == TombKind.PRODUCT && tomb.key.startsWith(REDIRECT_PREFIX))
            tomb.key.removePrefix(REDIRECT_PREFIX).substringBefore('>') else null
    val known = server.mapNotNull(::source).toHashSet()
    return enforceCatalogRedirects(snapshot.copy(
        tombs = snapshot.tombs.filterNot { source(it) in known } + server,
    ))
}
