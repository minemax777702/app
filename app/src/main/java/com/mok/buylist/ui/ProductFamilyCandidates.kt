package com.mok.buylist.ui

/** Presentation-only family candidates. Never use these keys as product IDs or price keys. */
private val familyPackagePattern = Regex("""(?<![\p{L}\p{N}.,])\d+(?:[.,]\d+)?\s*(?:кг|мл|kg|ml|гр\.?|г|g|л|l)(?![\p{L}\p{N}])""")

internal fun productFamilyDisplayName(name: String): String {
    val matches = familyPackagePattern.findAll(name.lowercase(java.util.Locale.ROOT)).toList()
    if (productFamilyCandidate(name) == "MASS:snickers super") return "SNICKERS Super"
    if (matches.size != 1 || productFamilyCandidate(name) == null) return name
    return name.replaceRange(matches.single().range, " ").trim().trimEnd(',', ';', '-', '·').trim()
        .replace(Regex("""\s+"""), " ")
}

internal fun cheapestFamilyVariant(rows: List<ProductSearchRow>): ProductSearchRow? =
    rows.minWithOrNull(compareBy<ProductSearchRow> { it.price == null }
        .thenBy { it.price ?: Long.MAX_VALUE }.thenBy { it.key })

internal fun removeProductFamilyMember(groups: Map<String, Set<String>>, familyKey: String, productKey: String): Map<String, Set<String>> {
    val members = groups[familyKey] ?: return groups
    if (productKey !in members) return groups
    val remaining = members - productKey
    return if (remaining.size >= 2) groups + (familyKey to remaining) else groups - familyKey
}

private val familyNumberPattern = Regex("""\d+(?:[.,]\d+)?%?|\p{L}[\p{L}\p{N}]*""")
private val ambiguousFamilyPack = Regex("""\d\s*[xх×*]|[xх×*]\s*\d""")

/** Limited word-form dictionary: do not stem arbitrary brands or flavour names. */
private val familyWordForms = mapOf(
    "батончики" to "батончик", "батончиков" to "батончик",
    "шоколадные" to "шоколадный", "шоколадного" to "шоколадный",
    "колбасы" to "колбаса", "вареные" to "вареная", "вареный" to "вареная",
    "йогурты" to "йогурт", "квасы" to "квас",
    "сникерс" to "snickers",
)

private fun familyTokens(name: String): List<String> =
    familyNumberPattern.findAll(name).map { match ->
        val token = match.value.replace(',', '.')
        familyWordForms[token] ?: token
    }.toList()

/** Keep all discriminating tokens, including taste, fat %, counts and recipe
 * variants. Only remove known redundant product descriptors, not arbitrary
 * unmatched words. All keys are suggestions and require a human confirmation.
 */
private fun canonicalFamilyTokens(tokens: List<String>): List<String> {
    val result = tokens.toMutableList()
    fun removePhrase(phrase: List<String>) {
        val index = result.windowed(phrase.size).indexOf(phrase)
        if (index >= 0) repeat(phrase.size) { result.removeAt(index) }
    }
    removePhrase(listOf("в", "ассортименте"))
    if ("квас" in result && "очаковский" in result) {
        result.removeAll { it == "очаково" }
        removePhrase(listOf("двойного", "брожения"))
    }
    if ("snickers" in result) {
        result.replaceAll { if (it == "супер") "super" else it }
        if ("super" in result) {
            // SNICKERS Super is also labelled as a chocolate bar with caramel,
            // peanuts and nougat. Remove only that complete, known recipe.
            // Other ingredients, "без", "dark", "mini", flavours etc. remain.
            val recipe = listOf("карамелью", "арахисом", "нугой")
            if (recipe.all(result::contains) && "без" !in result && "батончик" in result) {
                val recipeStart = result.indexOf("с")
                val recipeEnd = result.indexOfLast { it in recipe }
                if (recipeStart >= 0 && recipeEnd > recipeStart) {
                    val phrase = result.subList(recipeStart, recipeEnd + 1).toList()
                    if (phrase.filterNot { it == "с" || it == "и" }.sorted() == recipe.sorted())
                        repeat(phrase.size) { result.removeAt(recipeStart) }
                }
            }
            result.removeAll { it == "шоколадный" || it == "батончик" }
        }
    }
    return result
}

private fun familyIdentity(name: String, pack: String): String? {
    val lower = name.lowercase(java.util.Locale.ROOT).replace('ё', 'е')
    val packaging = pack.lowercase(java.util.Locale.ROOT)
    val matches = familyPackagePattern.findAll(lower).toList()
    if (matches.size > 1 || ambiguousFamilyPack.containsMatchIn(lower) ||
        ambiguousFamilyPack.containsMatchIn(packaging)) return null
    val inName = parsePackMeasure(name)
    val inPack = parsePackMeasure(pack)
    if (matches.isNotEmpty() && inName == null) return null
    if (familyPackagePattern.findAll(packaging).count() > 1) return null
    if (inName != null && inPack != null &&
        (inName.unit != inPack.unit || inName.amount.compareTo(inPack.amount) != 0)) return null
    val measure = inName ?: inPack ?: return null
    val title = if (matches.size == 1) lower.replaceRange(matches.single().range, " ") else lower
    val canonical = canonicalFamilyTokens(familyTokens(title))
    if (canonical.count { token -> token.any(Char::isLetter) } < 2) return null
    return measure.unit.name + ":" + canonical.sorted().joinToString(" ")
}

internal fun productFamilyCandidate(name: String): String? = familyIdentity(name, "")

internal fun productFamilyCandidateKey(name: String, pack: String = "", weighted: Boolean? = false): String? =
    if (weighted == true) null else familyIdentity(name, pack)

internal fun productFamilyCandidates(rows: List<ProductSearchRow>, excluded: Set<String> = emptySet()): Map<String, List<ProductSearchRow>> =
    rows.distinctBy { it.key }.mapNotNull { row ->
        if (row.key in excluded) return@mapNotNull null
        val name = row.custom?.name ?: row.lenta?.name ?: row.magnit?.name ?: return@mapNotNull null
        val weighted = row.custom?.isWeighted == true || row.lenta?.isWeighted == true || row.magnit?.isWeighted == true
        val key = productFamilyCandidateKey(name, row.lenta?.pack.orEmpty(), weighted) ?: return@mapNotNull null
        key to row
    }.groupBy({ it.first }, { it.second }).filterValues { it.size > 1 }

/** Confirmed groups are independent from catalog identities and never redirect purchases. */
internal class ProductFamilyPreferences(context: android.content.Context) {
    private val preferences = context.applicationContext.getSharedPreferences("product_families_v1", android.content.Context.MODE_PRIVATE)
    fun read(): Map<String, Set<String>> = preferences.all.mapNotNull { (key, value) ->
        val members = (value as? Set<*>)?.filterIsInstance<String>()?.toSet().orEmpty()
        if (key.startsWith("family:") && members.size >= 2) key to members else null
    }.toMap()
    fun readExcluded(): Set<String> = preferences.getStringSet("excluded_members", emptySet()).orEmpty().toSet()

    fun save(groups: Map<String, Set<String>>, excluded: Set<String> = readExcluded()) {
        val editor = preferences.edit()
        preferences.all.keys.filter { it.startsWith("family:") }.forEach { editor.remove(it) }
        groups.forEach { (key, members) -> if (members.size >= 2) editor.putStringSet(key, members) }
        editor.putStringSet("excluded_members", excluded.toSet())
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
