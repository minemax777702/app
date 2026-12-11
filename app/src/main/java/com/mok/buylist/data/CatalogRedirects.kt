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
    val candidates = tombs.filter { it.kind == TombKind.PRODUCT && it.key.startsWith(REDIRECT_PREFIX) }
        .mapNotNull { tomb ->
            val raw = tomb.key.removePrefix(REDIRECT_PREFIX)
            val source = raw.substringBefore('>')
            if ('>' !in raw || !(source.startsWith("custom:") || source.startsWith("store:"))) null
            else source to raw.substringAfter('>')
        }.groupBy({ it.first }, { it.second })

    // Неоднозначный, повреждённый или циклический редирект не является
    // конечной карточкой. Блокируем также все ведущие к нему цепочки.
    val edges = candidates.mapNotNull { (source, targets) ->
        val target = targets.distinct().singleOrNull() ?: return@mapNotNull null
        val valid = source != target && '>' !in target &&
            ((source.startsWith("custom:") && source.removePrefix("custom:").isNotBlank() &&
                ((target.startsWith("custom:") && target.removePrefix("custom:").isNotBlank()) ||
                    (target.startsWith("lenta:") && target.removePrefix("lenta:").isNotBlank()))) ||
                (source.startsWith("store:") && source.removePrefix("store:").isNotBlank() &&
                    target.startsWith("store:") && target.removePrefix("store:").isNotBlank()))
        if (valid) source to target else null
    }.toMap()
    val rejected = candidates.keys - edges.keys
    return edges.keys.mapNotNull { source ->
        val visited = hashSetOf(source)
        var current = edges.getValue(source)
        while (current in edges) {
            if (!visited.add(current)) return@mapNotNull null
            current = edges.getValue(current)
        }
        if (current in visited || current in rejected) null else source to current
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
