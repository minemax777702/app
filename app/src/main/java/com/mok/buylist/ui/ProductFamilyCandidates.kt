package com.mok.buylist.ui

/** Presentation-only family candidates. Never use these keys as product IDs or price keys. */
internal fun productFamilyCandidate(name: String): String? {
    val lower = name.lowercase(java.util.Locale.ROOT).replace('ё', 'е')
    // Only remove an unambiguous single package measure; keep model numbers,
    // fat percentages, flavours, counts and all other distinguishing attributes.
    val pattern = Regex("""(?<![\p{L}\p{N}.,])\d+(?:[.,]\d+)?\s*(?:кг|мл|гр\.?|г|л)(?![\p{L}\p{N}])""")
    val matches = pattern.findAll(lower).toList()
    if (matches.size != 1 || parsePackMeasure(name) == null ||
        Regex("""\d\s*[xх×*]|[xх×*]\s*\d""").containsMatchIn(lower)) return null
    val tokens = lower.replaceRange(matches.single().range, " ")
        .split(Regex("""[^\p{L}\p{N}%]+""")).filter { it.isNotBlank() }
    // Require multiple identifying tokens. No fuzzy similarity or automatic merging.
    return tokens.takeIf { it.size >= 3 }?.sorted()?.joinToString(" ")
}

internal fun productFamilyCandidates(rows: List<ProductSearchRow>): Map<String, List<ProductSearchRow>> =
    rows.mapNotNull { row ->
        val name = row.custom?.name ?: row.lenta?.name ?: row.magnit?.name ?: return@mapNotNull null
        if (row.custom?.isWeighted == true || row.lenta?.isWeighted == true || row.magnit?.isWeighted == true)
            return@mapNotNull null
        val measure = productMeasure(row.lenta?.pack.orEmpty(), name) ?: return@mapNotNull null
        val key = productFamilyCandidate(name) ?: return@mapNotNull null
        (measure.unit.name + ":" + key) to row
    }.groupBy({ it.first }, { it.second }).filterValues { it.map { row -> row.key }.distinct().size > 1 }
