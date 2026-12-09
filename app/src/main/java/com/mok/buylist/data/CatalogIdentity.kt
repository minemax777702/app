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
    val nodes = (lenta.map { "lenta:${it.id}" } +
        custom.filterNot { it.deleted }.map { "custom:${it.id}" }).distinct().sorted()
    val parent = nodes.associateWith { it }.toMutableMap()
    val lentaCount = nodes.associateWith { if (it.startsWith("lenta:")) 1 else 0 }.toMutableMap()
    fun root(key: String): String {
        var current = key
        while (parent[current] != current) current = parent.getValue(current)
        return current
    }
    fun join(first: String, second: String) {
        val a = root(first)
        val b = root(second)
        if (a == b || lentaCount.getValue(a) + lentaCount.getValue(b) > 1) return
        val canonical = minOf(a, b)
        val other = maxOf(a, b)
        parent[other] = canonical
        lentaCount[canonical] = lentaCount.getValue(a) + lentaCount.getValue(b)
    }
    val associations = sortedMapOf<String, MutableSet<String>>()
    fun assign(code: String, node: String) {
        if (node in parent && validProductBarcode(code)) {
            associations.getOrPut(code) { sortedSetOf() }.add(node)
        }
    }
    val deletedLentaCodes = lentaBarcodes.filter { it.deleted }.mapTo(HashSet()) { it.productId to it.code }
    lenta.forEach { product ->
        if ((product.id to product.ean) !in deletedLentaCodes) assign(product.ean, "lenta:${product.id}")
    }
    lentaBarcodes.filterNot { it.deleted }.forEach { assign(it.code, "lenta:${it.productId}") }

    val deletedOwnCodes = customBarcodes.filter { it.deleted }.mapTo(HashSet()) { it.productId to it.code }
    custom.filterNot { it.deleted }.forEach { product ->
        if ((product.id to product.barcode) !in deletedOwnCodes)
            assign(product.barcode, "custom:${product.id}")
    }
    customBarcodes.filterNot { it.deleted }.forEach { assign(it.code, "custom:${it.productId}") }

    // A custom entry with codes associated with more than one distinct Lenta
    // product is an unresolved conflict. Do not arbitrarily choose a winner.
    val conflictingCustoms = custom.filterNot { it.deleted }.mapNotNull { product ->
        val key = "custom:${product.id}"
        val linked = associations.values.filter { key in it }
            .flatMap { members -> members.filter { it.startsWith("lenta:") } }.toSet()
        if (linked.size > 1) key else null
    }.toSet()

    associations.values.forEach { keys ->
        // A code used by multiple distinct external catalog entries cannot
        // identify a single physical product reliably.
        if (keys.count { it.startsWith("lenta:") } > 1) return@forEach
        val ordered = keys.filterNot { it in conflictingCustoms }.sorted()
        for (key in ordered.drop(1)) join(ordered.first(), key)
    }
    val grouped = nodes.groupBy(::root)
    val identities = nodes.associateWith { node ->
        val related = grouped.getValue(root(node))
        related.filter { it.startsWith("lenta:") }.minOrNull()
            ?: related.minOrNull() ?: node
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
