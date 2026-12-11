package com.mok.buylist.data

/**
 * A stable, reversible identity projection across independently synced catalogs.
 *
 * This does not rewrite either catalog's external IDs or historic purchases.
 * Joining is derived from the live confirmed GS1 codes. Removing an alias
 * immediately separates the cards on both devices after sync.
 *
 * Never join two distinct Lenta products, including through a chain of
 * multiple barcodes on a custom product: that is an ambiguous collision.
 */
internal fun sharedCatalogIdentities(
    lenta: List<LentaProduct>,
    custom: List<CustomProduct>,
    lentaBarcodes: List<StoredProductBarcode>,
    customBarcodes: List<CustomProductBarcode>,
    redirects: Map<String, String> = emptyMap(),
): Map<String, String> {
    val units = lenta.associate { "lenta:${it.id}" to it.isWeighted } +
        custom.filterNot { it.deleted }.associate { "custom:${it.id}" to it.isWeighted }
    val nodes = units.keys.sorted()
    val neighbors = nodes.associateWith { sortedSetOf<String>() }
    val associations = sortedMapOf<String, MutableSet<String>>()

    // A globally unique GTIN is independent of its zero-padded representation.
    // Restricted-circulation labels require a store/provider namespace, which
    // this legacy read projection does not have.
    fun globalCode(raw: String): String? {
        val code = raw.trim()
        if (!validProductBarcode(code)) return null
        val normalized = code.padStart(14, '0')
        if (normalized.first() == '0' &&
            com.mok.buylist.sync.isVariableMeasureBarcode(normalized.drop(1))) return null
        return normalized
    }
    fun assign(code: String, node: String) {
        if (node !in neighbors) return
        val gtin = globalCode(code) ?: return
        associations.getOrPut(gtin) { sortedSetOf() }.add(node)
    }
    val deletedLentaCodes = lentaBarcodes.filter { it.deleted }
        .mapNotNull { row -> globalCode(row.code)?.let { row.productId to it } }.toSet()
    lenta.forEach { product ->
        val gtin = globalCode(product.ean)
        if (gtin != null && (product.id to gtin) !in deletedLentaCodes) assign(product.ean, "lenta:${product.id}")
    }
    lentaBarcodes.filterNot { it.deleted }.forEach { assign(it.code, "lenta:${it.productId}") }

    val deletedOwnCodes = customBarcodes.filter { it.deleted }
        .mapNotNull { row -> globalCode(row.code)?.let { row.productId to it } }.toSet()
    custom.filterNot { it.deleted }.forEach { product ->
        val gtin = globalCode(product.barcode)
        if (gtin != null && (product.id to gtin) !in deletedOwnCodes) assign(product.barcode, "custom:${product.id}")
    }
    customBarcodes.filterNot { it.deleted }.forEach { assign(it.code, "custom:${it.productId}") }

    // Build complete connected components before deciding identity. Greedy
    // union can otherwise assign a chain of ambiguous claims to whichever
    // Lenta article sorts first.
    associations.values.forEach { keys ->
        val first = keys.first()
        keys.drop(1).forEach { key ->
            neighbors.getValue(first).add(key)
            neighbors.getValue(key).add(first)
        }
    }
    val identities = mutableMapOf<String, String>()
    val visited = hashSetOf<String>()
    for (node in nodes) {
        if (!visited.add(node)) continue
        val component = mutableListOf(node)
        var index = 0
        while (index < component.size) {
            for (neighbor in neighbors.getValue(component[index++])) {
                if (visited.add(neighbor)) component.add(neighbor)
            }
        }
        val lentaKeys = component.filter { it.startsWith("lenta:") }
        val knownUnits = component.mapNotNull { units[it] }.distinct()
        val conflicted = lentaKeys.size > 1 || knownUnits.size > 1
        val canonical = lentaKeys.singleOrNull() ?: component.minOrNull() ?: node
        component.forEach { key -> identities[key] = if (conflicted) key else canonical }
    }
    return identities + redirects.mapValues { (_, target) -> identities[target] ?: target }
}


/**
 * A legacy receipt-only card has a name-based UUID, unlike a manually added
 * card or a provider article. Resolve only unpriced, barcode-free weighted
 * cards with exactly one chain link. This projection never deletes records.
 */
internal fun receiptProviderChain(
    product: CustomProduct,
    links: List<StoreProduct>,
    stores: List<ShoppingStore>,
    codes: List<CustomProductBarcode>,
): String? {
    if (product.deleted || product.barcode.isNotBlank() ||
        product.estimatedPriceKopecks != null ||
        runCatching { java.util.UUID.fromString(product.id).version() }.getOrNull() != 3 ||
        codes.any { it.productId == product.id && !it.deleted }) return null
    val activeStores = stores.filterNot { it.deleted }.associateBy { it.id }
    val productLinks = links.filter { !it.deleted && it.productKey == customKey(product.id) &&
        it.storeId in activeStores }
    if (productLinks.isEmpty() || productLinks.any { it.priceKopecks != null }) return null
    return productLinks.map { link ->
        when (activeStores.getValue(link.storeId).nameKey) {
            nameKeyOf("Магнит") -> "magnit"
            nameKeyOf("Лента") -> "lenta"
            else -> null
        }
    }.distinct().singleOrNull()
}

/** Resolve only unique same-chain weighted articles in the shared catalog.
 * This is a reversible read projection, not a catalog merge or fiscal rewrite.
 */
internal fun receiptAwareCatalogIdentities(
    lenta: List<LentaProduct>,
    custom: List<CustomProduct>,
    lentaBarcodes: List<StoredProductBarcode>,
    customBarcodes: List<CustomProductBarcode>,
    redirects: Map<String, String>,
    links: List<StoreProduct>,
    stores: List<ShoppingStore>,
): Map<String, String> {
    val base = sharedCatalogIdentities(lenta, custom, lentaBarcodes, customBarcodes, redirects)
    val result = base.toMutableMap()
    val magnitStores = stores.filter { !it.deleted && it.nameKey == nameKeyOf("Магнит") }.mapTo(HashSet()) { it.id }
    val magnitKeys = links.filter { !it.deleted && it.storeId in magnitStores }.mapTo(HashSet()) {
        base[it.productKey] ?: it.productKey
    }
    val magnit = custom.filter { !it.deleted &&
        magnitArticleForProduct(customKey(it.id), redirects) != null &&
        (base[customKey(it.id)] ?: customKey(it.id)) in magnitKeys }
    for (product in custom) {
        val key = customKey(product.id)
        if (base[key] != key || key in redirects || key in redirects.values) continue
        val chain = receiptProviderChain(product, links, stores, customBarcodes) ?: continue
        if (receiptCatalogName(product.name, product.isWeighted).isBlank()) continue
        val candidates = when (chain) {
            "lenta" -> lenta.map { ReceiptCatalogOption("lenta:${it.id}", it.name, it.isWeighted,
                null, official = true, pack = it.pack) }
            "magnit" -> magnit.map { ReceiptCatalogOption(customKey(it.id), it.name, it.isWeighted,
                null, official = true) }
            else -> emptyList()
        }
        val line = ReceiptLine(product.name, if (product.isWeighted) 11 else 0,
            java.math.BigDecimal.ONE, -1, -1, "")
        val target = receiptCatalogMatch(line, candidates).options.singleOrNull()?.key ?: continue
        if (target != key) result[key] = base[target] ?: target
    }
    // A unique weighted product with the complete same name in both chains
    // can share its card immediately. Keep raw article IDs for independent
    // refresh until an administrator confirms a durable merge.
    val officialMagnit = magnit.filter { it.isWeighted && result[customKey(it.id)] == customKey(it.id) }
    val officialLenta = lenta.filter { it.isWeighted == true }
    for (product in officialMagnit) {
        val key = customKey(product.id)
        val matchingLenta = officialLenta.filter { receiptCatalogNamesMatch(it.name, product.name, true) }
        val target = matchingLenta.singleOrNull() ?: continue
        if (officialMagnit.count { receiptCatalogNamesMatch(it.name, target.name, true) } != 1) continue
        if (product.barcode.isNotBlank() || customBarcodes.any { it.productId == product.id && !it.deleted }) continue
        val targetKey = "lenta:${target.id}"
        if (magnitArticleForProduct(targetKey, redirects) != null) continue
        // Map the whole existing group (including receipt aliases), not just its root.
        result.entries.filter { it.value == key }.map { it.key }.forEach { result[it] = targetKey }
    }
    return result
}


/** Resolve display names without rewriting fiscal receipt lines or purchase amounts. */
internal fun catalogDisplayNames(
    lenta: List<LentaProduct>, custom: List<CustomProduct>, identities: Map<String, String>,
    redirects: Map<String, String>,
): Map<String, String> {
    val official = lenta.associate { "lenta:${it.id}" to it.name } + custom.filter {
        !it.deleted && magnitArticleForProduct(customKey(it.id), redirects) != null
    }.associate { customKey(it.id) to it.name }
    return official + identities.mapNotNull { (source, target) ->
        official[target]?.let { source to it }
    }.toMap()
}

internal fun archiveWithCatalogNames(archive: ArchivedList, names: Map<String, String>): ArchivedList {
    val titles = archive.names.mapIndexed { index, original ->
        val event = decodePurchaseEvent(archive.events[index])
        val key = event?.customProductId?.takeIf { it.isNotBlank() }?.let(::customKey)
            ?: event?.productId?.let { "lenta:$it" }
        names[key] ?: original
    }
    return archive.copy(items = titles.joinToString("\n"))
}
