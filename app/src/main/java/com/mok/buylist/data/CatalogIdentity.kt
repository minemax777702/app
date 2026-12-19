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
    val index = CatalogBarcodeIndex(custom, lenta, customBarcodes, lentaBarcodes)
    nodes.forEach { node -> index.codes(node).forEach { code -> assign(code, node) } }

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
    val redirectedTargets = redirects.values.toHashSet()
    val linksByKey = links.groupBy { it.productKey }
    val codesById = customBarcodes.groupBy { it.productId }
    val lentaCandidates by lazy(LazyThreadSafetyMode.NONE) {
        lenta.map { ReceiptCatalogOption("lenta:${it.id}", it.name, it.isWeighted, null, official = true, pack = it.pack) }
    }
    val magnitCandidates by lazy(LazyThreadSafetyMode.NONE) {
        magnit.map { ReceiptCatalogOption(customKey(it.id), it.name, it.isWeighted, null, official = true) }
    }
    for (product in custom) {
        val key = customKey(product.id)
        if (base[key] != key || key in redirects || key in redirectedTargets) continue
        val chain = receiptProviderChain(product, linksByKey[key].orEmpty(), stores, codesById[product.id].orEmpty()) ?: continue
        if (receiptCatalogName(product.name, product.isWeighted).isBlank()) continue
        val candidates = when (chain) {
            "lenta" -> lentaCandidates
            "magnit" -> magnitCandidates
            else -> emptyList()
        }
        val line = ReceiptLine(product.name, if (product.isWeighted) 11 else 0,
            java.math.BigDecimal.ONE, -1, -1, "")
        val target = receiptCatalogMatch(line, candidates).options.singleOrNull()?.key ?: continue
        if (target != key) result[key] = base[target] ?: target
    }
    // Cross-chain identity requires unique complete names and compatible units.
    // For packaged goods require an explicit pack size; never infer it from price.
    val barcodeIndex = CatalogBarcodeIndex(custom, lenta, customBarcodes, lentaBarcodes)
    fun packagedName(name: String): String? {
        val normalized = receiptCatalogName(name, false)
            .replace(Regex("""(?<![\p{L}\p{N}])без\s+змж(?![\p{L}\p{N}])"""), " ")
            .replace(Regex("""\s+"""), " ").trim()
        return normalized.takeIf {
            Regex("""(?<![\p{L}\p{N}])\d+(?:\.\d+)?(?:g|ml)(?![\p{L}\p{N}])""").containsMatchIn(it)
        }
    }
    // Compare normalized product attributes, not individual brand or article names.
    fun signature(name: String, weighted: Boolean?): String? {
        if (weighted == true) return "weight:" + receiptCatalogName(name, true).split(" ").sorted().joinToString(" ")
        val normalized = packagedName(name) ?: return null
        val tokens = normalized.removeSuffix(" в ассортименте").trim()
            .split(Regex("""\s+""")).map { token ->
                when {
                    token.endsWith("ые") && token.length > 5 -> token.dropLast(2) + "ый"
                    token.endsWith("чики") -> token.dropLast(1)
                    else -> token
                }
            }
        return "pack:" + tokens.joinToString(" ")
    }
    fun compatible(first: String, second: String): Boolean {
        if (first == second) return true
        if (!first.startsWith("pack:") || !second.startsWith("pack:")) return false
        val left = first.removePrefix("pack:").split(" ")
        val right = second.removePrefix("pack:").split(" ")
        val short = if (left.size <= right.size) left else right
        val long = if (left.size <= right.size) right else left
        if (short.size == long.size) return false
        // Explicit quantities, percentages and other numeric attributes must agree.
        if (short.filter { it.any(Char::isDigit) } != long.filter { it.any(Char::isDigit) }) return false
        // A composition clause may supplement an otherwise identical article.
        // Require two identifying tokens after the clause, in addition to the pack.
        for (start in long.indices) {
            if (long[start] != "с") continue
            for (end in start + 2..long.size - 3) {
                if (long.subList(start, end).none { it == "и" }) continue
                if (long.take(start) + long.drop(end) == short) return true
            }
        }
        // A single extra manufacturer-like token between the category and a
        // named adjectival article is permitted only with unique mutual matches.
        return short.size == 3 && long.size == 4 &&
            short[0] == long[0] && short[1] == long[2] && short[2] == long[3] &&
            short[1].endsWith("ская") && long[1].all { it.isLetter() } &&
            !long[1].endsWith("ая") && !long[1].endsWith("ый")
    }
    val lentaSignatures = lenta.mapNotNull { product ->
        signature(product.name, product.isWeighted)?.let { it to product }
    }
    val magnitSignatures = magnit.mapNotNull { product ->
        signature(product.name, product.isWeighted)?.let { it to product }
    }
    fun bucket(value: String): String = if (value.startsWith("pack:"))
        value.split(" ").filter { it.any(Char::isDigit) }.joinToString(" ") else value
    val lentaByBucket = lentaSignatures.groupBy { bucket(it.first) }
    val magnitByBucket = magnitSignatures.groupBy { bucket(it.first) }
    for ((signature, product) in magnitSignatures) {
        val key = customKey(product.id)
        if (result[key] != key || key in redirects || key in redirectedTargets) continue
        val match = lentaByBucket[bucket(signature)].orEmpty()
            .filter { compatible(signature, it.first) }.singleOrNull() ?: continue
        val target = match.second
        if (magnitByBucket[bucket(signature)].orEmpty().count { compatible(match.first, it.first) } != 1) continue
        val targetKey = "lenta:${target.id}"
        if (targetKey in redirects || targetKey in redirectedTargets) continue
        if (magnitArticleForProduct(targetKey, redirects) != null) continue
        // Different GTINs may identify the same packaged product. Keep both
        // provider claims, but never absorb a code owned by a third identity.
        val allowed = setOf(key, targetKey)
        val codes = barcodeIndex.codes(key) + barcodeIndex.codes(targetKey)
        if (codes.any { code -> barcodeIndex.exact(code).any { owner ->
                (result[owner] ?: owner) !in allowed
            } }) continue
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
    val events = archive.events
    val titles = archive.names.mapIndexed { index, original ->
        val event = decodePurchaseEvent(events[index])
        val key = event?.customProductId?.takeIf { it.isNotBlank() }?.let(::customKey)
            ?: event?.productId?.let { "lenta:$it" }
        names[key] ?: original
    }
    return archive.copy(items = titles.joinToString("\n"))
}
