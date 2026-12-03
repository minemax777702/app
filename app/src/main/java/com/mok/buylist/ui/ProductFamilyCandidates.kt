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
    val canonicalTokens = canonicalFamilyTokens(tokens)
    // Suggestions require confirmation; never group a single generic word.
    return canonicalTokens.takeIf { it.size >= 2 }?.sorted()?.joinToString(" ")
}

/** Убираем только проверяемые вариации маркировки конкретной линейки.
 * Вкус, состав, жирность, числа и прочие признаки остаются частью ключа.
 * Ключ используется исключительно для предложений, а не для слияния SKU.
 */
private fun canonicalFamilyTokens(tokens: List<String>): List<String> {
    if ("квас" !in tokens || "очаковский" !in tokens) return tokens

    val result = tokens.filterNot { it == "очаково" }.toMutableList()
    val fermentation = listOf("двойного", "брожения")
    val index = result.windowed(fermentation.size).indexOf(fermentation)
    if (index >= 0) repeat(fermentation.size) { result.removeAt(index) }
    return result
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

/** Confirmed groups are independent from catalog identities and never redirect purchases. */
internal class ProductFamilyPreferences(context: android.content.Context) {
    private val preferences = context.applicationContext.getSharedPreferences("product_families_v1", android.content.Context.MODE_PRIVATE)
    fun read(): Map<String, Set<String>> = preferences.all.mapNotNull { (key, value) ->
        val members = (value as? Set<*>)?.filterIsInstance<String>()?.toSet().orEmpty()
        if (key.startsWith("family:") && members.size >= 2) key to members else null
    }.toMap()
    fun save(groups: Map<String, Set<String>>) {
        val editor = preferences.edit().clear()
        groups.forEach { (key, members) -> if (members.size >= 2) editor.putStringSet(key, members) }
        editor.apply()
    }
}
internal fun confirmProductFamily(groups: Map<String, Set<String>>, members: Set<String>): Map<String, Set<String>> {
    require(members.size >= 2)
    val overlapping = groups.filterValues { it.any(members::contains) }
    val combined = members + overlapping.values.flatten()
    val key = overlapping.keys.minOrNull() ?: ("family:" + java.util.UUID.randomUUID())
    return groups.filterKeys { it !in overlapping } + (key to combined)
}
