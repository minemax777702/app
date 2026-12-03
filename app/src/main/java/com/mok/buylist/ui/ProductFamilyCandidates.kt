package com.mok.buylist.ui

/** Presentation-only family candidates. Never use these keys as product IDs or price keys. */
private val familyPackagePattern = Regex("""(?<![\p{L}\p{N}.,])\d+(?:[.,]\d+)?\s*(?:кг|мл|kg|ml|гр\.?|г|g|л|l)(?![\p{L}\p{N}])""")

internal fun productFamilyDisplayName(name: String): String {
    val lower = name.lowercase(java.util.Locale.ROOT).replace('ё', 'е')
    val matches = familyPackagePattern.findAll(lower).toList()
    val withoutWeight = name.trim().replace(looseWeightDescriptor, "")
    val title = if (matches.size == 1 && productFamilyCandidate(name) != null)
        withoutWeight.replace(familyPackagePattern, " ") else withoutWeight
    val tokens = canonicalFamilyTokens(familyTokens(title.lowercase(java.util.Locale.ROOT).replace('ё', 'е')))
    if (productFamilyCandidate(name) == "MASS:snickers super") return "SNICKERS Super"
    if (tokens.toSet() == setOf("квас", "очаковский")) return "Квас Очаковский"
    return title.trim().trimEnd(',', ';', '-', '·').trim().replace(Regex("""\s+"""), " ")
}

/** The family title is independent of the cheapest variant and its artwork.
 * Category-level names are only applied to the family, not to individual cards.
 */
internal fun productFamilyDisplayName(names: Collection<String>): String {
    val titles = names.filter { it.isNotBlank() }.distinct()
    if (titles.isEmpty()) return "Варианты товара"
    val tokens = titles.map { familyTokens(it.lowercase(java.util.Locale.ROOT).replace('ё', 'е')).toSet() }
    val shebaBrands = setOf("sheba", "шеба", "шиба")
    val wetWords = setOf("влажный", "влажного", "влажная", "влажное", "влажные")
    val dryWords = setOf("сухой", "сухого", "сухая", "сухое", "сухие")
    if (tokens.all { words -> words.any { it in shebaBrands } && words.none { it in dryWords } } &&
        tokens.any { words -> "корм" in words && words.any { it in wetWords } }) {
        return "Влажный корм Sheba"
    }
    val normalized = titles.map { productFamilyDisplayName(it) }.distinct()
    return normalized.minWith(compareBy<String> { it.length }
        .thenBy { it.lowercase(java.util.Locale.ROOT) }.thenBy { it })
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

private val looseWeightDescriptor = Regex("""(?:[\s,;()\-]+)(?:весов(?:ые|ой|ая|ое|ых)|на\s+вес|вес\.?)\s*[\s,;.)]*$""", RegexOption.IGNORE_CASE)

/** The learning signature preserves all other descriptors, including flavours and percentages. */
private fun learningFamilyTokens(name: String): Set<String>? {
    val lower = name.lowercase(java.util.Locale.ROOT).replace('ё', 'е')
    val measures = familyPackagePattern.findAll(lower).toList()
    if (measures.size > 1 || ambiguousFamilyPack.containsMatchIn(lower)) return null
    val withoutPack = if (measures.size == 1) lower.replaceRange(measures.single().range, " ") else lower
    val title = withoutPack.trim().replace(looseWeightDescriptor, "")
    return canonicalFamilyTokens(familyTokens(title)).toSet().takeIf { it.any { token -> token.any(Char::isLetter) } }
}

internal fun productFamilyCandidateKey(name: String, pack: String = "", weighted: Boolean? = false): String? {
    if (ambiguousFamilyPack.containsMatchIn(name) || ambiguousFamilyPack.containsMatchIn(pack)) return null
    if (weighted != true) familyIdentity(name, pack)?.let { return it }
    if (weighted != true && (parsePackMeasure(name) != null || parsePackMeasure(pack) != null)) return null
    return learningFamilyTokens(name)?.let { "LOOSE:" + it.sorted().joinToString(" ") }
}

private data class FamilyLearningRule(val first: Set<String>, val second: Set<String>)

private fun learnedFamilyRule(first: Set<String>, second: Set<String>): FamilyLearningRule? {
    val common = first intersect second
    if (common.count { it.any(Char::isLetter) } < 2) return null
    val left = first - common
    val right = second - common
    if (left == right || left.size > 1 || right.size > 1 ||
        (left + right).any { token -> token.any { !it.isLetter() } }) return null
    return if (left.sorted().joinToString(" ") < right.sorted().joinToString(" "))
        FamilyLearningRule(left, right) else FamilyLearningRule(right, left)
}

/** Confirmed families are the training data. A pattern is transferable to other
 * names only after two independent families confirm it. Suggestions never change identities. */
internal fun productFamilyCandidates(
    rows: List<ProductSearchRow>,
    excluded: Set<String> = emptySet(),
    confirmed: Map<String, Set<String>> = emptyMap(),
): Map<String, List<ProductSearchRow>> {
    val available = rows.distinctBy { it.key }.filterNot { it.key in excluded }
    fun name(row: ProductSearchRow) = row.custom?.name ?: row.lenta?.name ?: row.magnit?.name
    val signatures = available.mapNotNull { row ->
        name(row)?.let(::learningFamilyTokens)?.let { row.key to it }
    }.toMap()
    val signatureIndex = available.mapNotNull { row ->
        signatures[row.key]?.let { it to row }
    }.groupBy({ it.first }, { it.second })
    val byKey = available.associateBy { it.key }
    val result = linkedMapOf<String, List<ProductSearchRow>>()
    val seen = hashSetOf<Set<String>>()
    fun propose(key: String, variants: List<ProductSearchRow>) {
        val distinct = variants.distinctBy { it.key }
        val keys = distinct.mapTo(HashSet()) { it.key }
        if (keys.size < 2 || confirmed.values.any { it.containsAll(keys) } || !seen.add(keys)) return
        result[key] = distinct
    }
    available.mapNotNull { row ->
        val title = name(row) ?: return@mapNotNull null
        val weighted = row.custom?.isWeighted == true || row.lenta?.isWeighted == true || row.magnit?.isWeighted == true
        productFamilyCandidateKey(title, row.lenta?.pack.orEmpty(), weighted)?.let { it to row }
    }.groupBy({ it.first }, { it.second }).forEach { (key, variants) -> propose(key, variants) }

    val evidence = mutableMapOf<FamilyLearningRule, MutableSet<String>>()
    for ((family, members) in confirmed.toSortedMap()) {
        val known = members.mapNotNull(signatures::get).distinct()
        val matching = known.flatMap { signatureIndex[it].orEmpty() }
        propose("learned-family:$family", members.mapNotNull(byKey::get) + matching)
        for (index in known.indices) {
            for (other in index + 1 until known.size) {
                val rule = learnedFamilyRule(known[index], known[other]) ?: continue
                evidence.getOrPut(rule) { mutableSetOf() }.add(family)
            }
        }
    }
    for ((rule, families) in evidence) {
        if (families.size < 2) continue
        for ((signature, variants) in signatureIndex) {
            if (!signature.containsAll(rule.first) || signature.any { it in rule.second }) continue
            val common = signature - rule.first
            if (common.count { it.any(Char::isLetter) } < 2) continue
            val matching = signatureIndex[common + rule.second].orEmpty()
            if (matching.isEmpty()) continue
            val key = "learned-pattern:" + (signature.sorted().joinToString(" ")) + ":" +
                rule.first.sorted().joinToString(" ") + ":" + rule.second.sorted().joinToString(" ")
            propose(key, variants + matching)
        }
    }
    return result
}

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
