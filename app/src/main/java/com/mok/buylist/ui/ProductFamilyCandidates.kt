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
    val wetWords = familyWet
    val dryWords = setOf("сухой", "сухого", "сухая", "сухое", "сухие")
    if (tokens.all { words -> words.any { it in shebaBrands } && words.none { it in dryWords } } &&
        tokens.any { words -> "корм" in words && words.any { it in wetWords } }) {
        return "Влажный корм Sheba"
    }
    val signatures = titles.mapNotNull { familySignature(FamilyCandidateItem("", it)) }
    if (signatures.size == titles.size && signatures.map { it.context }.distinct().size == 1) {
        val first = signatures.first()
        if (first.context?.startsWith("корм:") == true && signatures.all { familyComparisonCore(it) == familyComparisonCore(first) }) {
            val brand = first.core.filter { it !in setOf("корм", "влажный", "сухой") }
            if (brand.isNotEmpty()) {
                val originals = titles.flatMap { familyNumberPattern.findAll(it).map { match -> match.value }.toList() }
                val display = brand.map { word ->
                    originals.filter { familyComparableWord(it) == familyComparableWord(word) }
                        .sortedWith(compareBy<String> { it == it.uppercase(java.util.Locale.ROOT) }
                            .thenBy { it.length }.thenBy { it })
                        .firstOrNull() ?: word
                }.joinToString(" ")
                val prefix = if ("влажный" in first.core) "Влажный корм" else "Сухой корм"
                return prefix + " " + display.replaceFirstChar { it.titlecase(java.util.Locale.ROOT) }
            }
        }
        val common = signatures.map(::familyComparisonCore).reduce { a, b -> a intersect b }
        if (first.category != null && common.size >= 2 && signatures.all { familyComparisonCore(it) == common }) {
            val shortest = titles.minWith(compareBy<String> { it.length }.thenBy { it })
            val original = familyNumberPattern.findAll(shortest).map { it.value }.toList()
            val used = hashSetOf<String>()
            val words = original.filter { word -> familyComparableWord(word) in common && used.add(familyComparableWord(word)) }
            if (used.size == common.size) return words.joinToString(" ").replaceFirstChar { it.titlecase(java.util.Locale.ROOT) }
        }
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

internal data class FamilyCandidateItem(val key: String, val name: String, val pack: String = "", val weighted: Boolean? = false)

private val familyCategories = mapOf(
    "корм" to setOf("корм", "корма"),
    "молоко" to setOf("молоко"),
    "йогурт" to setOf("йогурт"),
    "кефир" to setOf("кефир"),
    "творог" to setOf("творог"),
    "сметана" to setOf("сметана"),
    "сливки" to setOf("сливки"),
    "квас" to setOf("квас"),
    "чай" to setOf("чай"),
    "кофе" to setOf("кофе"),
    "батончик" to setOf("батончик"),
    "мороженое" to setOf("мороженое"),
    "шоколад" to setOf("шоколад"),
    "колбаса" to setOf("колбаса"),
    "чипсы" to setOf("чипсы"),
    "сок" to setOf("сок"),
    "напиток" to setOf("напиток"),
    "вода" to setOf("вода"),
    "лимонад" to setOf("лимонад"),
    "печенье" to setOf("печенье"),
    "крекер" to setOf("крекер"),
    "вафли" to setOf("вафли"),
    "сыр" to setOf("сыр"),
    "лапша" to setOf("лапша"),
    "вермишель" to setOf("вермишель"),
    "приправа" to setOf("приправа", "приправы"),
    "майонез" to setOf("майонез"),
    "кетчуп" to setOf("кетчуп"),
    "соус" to setOf("соус", "соусы"),
    "мармелад" to setOf("мармелад"),
    "пастила" to setOf("пастила"),
    "резинка" to setOf("резинка"),
    "хлеб" to setOf("хлеб"),
    "сосиски" to setOf("сосиски", "сосиска"),
    "сардельки" to setOf("сардельки"),
    "ветчина" to setOf("ветчина"),
    "макароны" to setOf("макароны"),
    "рис" to setOf("рис"),
    "масло" to setOf("масло"),
    "апельсины" to setOf("апельсин", "апельсины"),
    "лимоны" to setOf("лимон", "лимоны"),
    "бананы" to setOf("банан", "бананы"),
    "мандарины" to setOf("мандарин", "мандарины"),
    "яблоки" to setOf("яблоко", "яблоки"),
    "груши" to setOf("груша", "груши"),
    "томаты" to setOf("томат", "томаты", "помидор", "помидоры"),
    "огурцы" to setOf("огурец", "огурцы"),
    "салат" to setOf("салат"),
    "морковь" to setOf("морковь"),
    "лук" to setOf("лук"),
)
private val familyFoodVariants = setOf("корм", "йогурт", "творог", "батончик", "шоколад", "мороженое",
    "чипсы", "сок", "напиток", "вода", "лимонад", "печенье", "крекер", "вафли", "лапша", "вермишель", "чай", "квас",
    "приправа", "кетчуп", "соус", "мармелад", "пастила", "резинка", "сыр", "майонез")
private val familyDairy = setOf("молоко", "йогурт", "кефир", "творог", "сметана", "сливки", "сыр", "масло", "майонез")
private val familyFlavor = Regex("""(?:клубник|клубнич|ванил|малин|малинов|черник|чернич|вишн|шоколадн|персик|абрикос|банан|яблок|яблоч|лимон|апельсин|манго|кокос|карамел|арахис|миндал|фундук|орех|мят|ягод|говядин|телятин|куриц|курин|индейк|лосос|тунц|тунец|утк|кролик|бекон|сырн|сметанн|гриб|паприк|томат|сыр|соль|солен|медов|мед|форел|кревет|горох|шпинат|печен|клюкв|груш|ананас|грейпфрут|чернослив|фисташ|брусник|смородин|имбир|кориц|чеснок|лук|укроп|васаби|чили|папай|дын|арбуз|маракуй|личи|гранат|фейхоа)(?:[а-я]*)""")
private val familyCount = Regex("""(?iu)(?:\d+\s*[xх×*]\s*)?\d+(?:[.,]\d+)?\s*(?:кг|мл|kg|ml|гр\.?|г|g|л|l|шт\.?|штук|pcs)(?![\p{L}\p{N}])(?:\s*[xх×*]\s*\d+)?""")
private val familyVariantWords = setOf("вкус", "вкусом", "аромат", "ароматом", "со", "с", "и", "в", "на", "ассортименте")
private val familyWet = setOf("влажный", "влажного", "влажная", "влажное", "влажные", "консервированный", "консервированная", "консервированное", "консервированные")
private val familyDry = setOf("сухой", "сухого", "сухая", "сухое", "сухие")
private val familyPetDescription = setOf("для", "взрослых", "взрослые", "кошек", "кошки", "котов", "котят", "собак",
    "ломтики", "кусочки", "желе", "соусе", "соус", "паштет")

private val familyEnglishFlavors = setOf("vanilla", "strawberry", "raspberry", "blueberry", "cherry", "chocolate", "banana", "apple",
    "peach", "mango", "lemon", "orange", "caramel", "peanut", "almond", "hazelnut", "mint", "coconut", "pineapple",
    "beef", "chicken", "turkey", "salmon", "tuna", "duck", "rabbit", "bacon", "cheese", "onion", "garlic", "paprika",
    "crab", "shrimp", "mushroom", "honey", "cinnamon")
private val familyFlavorPhrases = listOf("зеленый лук", "сметана и зелень", "сметана зелень", "green onion", "sour cream",
    "sour cream and onion", "сыр и бекон", "морская соль", "sea salt", "соленая карамель", "salted caramel")
private fun isFamilyFlavor(token: String): Boolean = familyFlavor.matches(token) || token in familyEnglishFlavors

private val familyFreshProduce = setOf("апельсины", "лимоны", "бананы", "мандарины", "яблоки", "груши", "томаты", "огурцы", "морковь", "лук", "салат")
private val familyGenericDescriptors = setOf("для", "взрослых", "взрослые", "кошек", "кошки", "котов", "котят", "собак",
    "ломтики", "кусочки", "желе", "соусе", "соус", "паштет", "нежный", "натуральная", "коллекция", "добавлением")
private val familyLineMarkers = setOf("mini", "super", "max", "maxi", "classic", "organic", "zero", "light", "dark", "pro",
    "мини", "супер", "макси", "классический", "органик", "безлактозное", "растительное", "сухой", "влажный",
    "пастеризованное", "ультрапастеризованное", "топленое", "копченый", "плавленый", "творожный")
private val familyLatinAliases = mapOf("lays" to "lays", "leis" to "lays", "leys" to "lays", "lejs" to "lays",
    "lay" to "lays", "sheba" to "sheba", "shiba" to "sheba", "snickers" to "snickers", "snikers" to "snickers")
private val familyTransliteration = mapOf(
    'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ж' to "zh",
    'з' to "z", 'и' to "i", 'й' to "i", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n",
    'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f",
    'х' to "kh", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "shch", 'ъ' to "", 'ы' to "y",
    'ь' to "", 'э' to "e", 'ю' to "yu", 'я' to "ya"
)

/** Transliteration is used for comparison only. Original names and spelling stay intact. */
internal fun familyComparableWord(word: String): String {
    val lower = word.lowercase(java.util.Locale.ROOT).replace('ё', 'е')
    val latin = lower.map { familyTransliteration[it] ?: it.toString() }.joinToString("")
    return familyLatinAliases[latin] ?: latin
}

private fun familyCategory(word: String): String? =
    familyCategories.entries.firstOrNull { word in it.value }?.key

private fun familyComparisonCore(signature: FamilySignature): Set<String> =
    signature.core.mapTo(linkedSetOf(), ::familyComparableWord) + protectedFamilyWords(signature)

private fun petBrand(tokens: List<String>, rawName: String): Set<String> {
    val index = tokens.indexOfFirst { familyCategory(it) == "корм" }
    val ordered = if (index >= 0) tokens.drop(index + 1) + tokens.take(index) else tokens
    fun eligible(word: String) = word.any(Char::isLetter) && word !in familyGenericDescriptors &&
        word !in familyVariantWords && word !in familyWet && word !in familyDry &&
        word !in familyLineMarkers && !isFamilyFlavor(word) && familyCategory(word) == null
    val first = ordered.firstOrNull(::eligible) ?: return emptySet()
    val originals = familyNumberPattern.findAll(rawName).map { it.value }.toList()
    val indexInName = originals.indexOfFirst { familyComparableWord(it) == familyComparableWord(first) }
    if (indexInName < 0) return setOf(first)
    val rawFirst = originals[indexInName]
    val allCaps = rawFirst.length > 1 && rawFirst.all(Char::isUpperCase)
    val titleCase = rawFirst.firstOrNull()?.isUpperCase() == true && !allCaps
    if (!allCaps && !titleCase) return setOf(first)
    val brand = linkedSetOf(first)
    // Keep multiword brands distinct rather than comparing just the first word.
    for (next in originals.drop(indexInName + 1).take(2)) {
        val normalized = next.lowercase(java.util.Locale.ROOT).replace('ё', 'е')
        val nextAllCaps = next.length > 1 && next.all(Char::isUpperCase)
        if (!eligible(normalized) || (allCaps && !nextAllCaps) ||
            (titleCase && (next.firstOrNull()?.isUpperCase() != true || nextAllCaps))) break
        brand.add(normalized)
    }
    return brand
}

private data class FamilySignature(val category: String?, val context: String?, val words: Set<String>, val core: Set<String>)

private fun familySignature(item: FamilyCandidateItem): FamilySignature? {
    val lower = item.name.lowercase(java.util.Locale.ROOT).replace('ё', 'е')
    val text = familyCount.replace(lower.replace(Regex("""\blay['’]s\b"""), "lays"), " ")
        .replace(Regex("""\bбез\s+змж\b"""), " ").replace(Regex("""\bсвеж(?:ий|ая|ие|ее)\b"""), " ")
        .trim().replace(looseWeightDescriptor, "")
    val explicitFlavor = Regex("""(?:\s|,)(?:со?\s+вкусом|с\s+ароматом)\s+.+$""")
    val tokens = canonicalFamilyTokens(familyTokens(text)).map {
        when (it) {
            "шеба", "шиба" -> "sheba"
            in familyWet -> "влажный"
            in familyDry -> "сухой"
            else -> it
        }
    }
    val category = tokens.firstNotNullOfOrNull(::familyCategory)
        ?: if ("snickers" in tokens && "super" in tokens && "мороженое" !in tokens) "батончик" else null
    val context = if (category == "корм") when {
        "влажный" in tokens -> "корм:влажный"
        "сухой" in tokens -> "корм:сухой"
        else -> null
    } else category
    val words = tokens.map { if (familyCategory(it) == category) category ?: it else it }.toSet()
    if (category == "корм" && context != null) {
        val brand = petBrand(tokens, item.name)
        if (brand.isNotEmpty()) {
            val species = when {
                tokens.any { it in setOf("собак", "собаки", "собака", "щенков") } -> "dog"
                tokens.any { it in setOf("котят", "котенок") } -> "kitten"
                else -> "cat-or-unspecified"
            }
            return FamilySignature(category, "$context:$species", words, setOf("корм", context.substringAfter(':')) + brand)
        }
    }
    val coreTokens = if (category in familyFoodVariants && explicitFlavor.containsMatchIn(text)) {
        val prefix = canonicalFamilyTokens(familyTokens(explicitFlavor.replace(text, ""))).toSet()
        tokens.filter { it in prefix || (it == "sheba" && prefix.any { word -> word in setOf("шеба", "шиба") }) ||
            (it == "влажный" && prefix.any { word -> word in familyWet }) || (it == "сухой" && prefix.any { word -> word in familyDry }) }
    } else tokens
    val variantPhraseTokens = if (category in familyFoodVariants) familyFlavorPhrases.flatMap { phrase ->
        val parts = phrase.split(' ')
        if (coreTokens.windowed(parts.size).any { it == parts }) parts else emptyList()
    }.toSet() else emptySet()
    val core = coreTokens.map { if (familyCategory(it) == category) category ?: it else it }.filterNot { token ->
        (category in familyDairy && token.endsWith("%")) ||
            (category in familyFoodVariants && token != category && token !in familyLineMarkers &&
                (isFamilyFlavor(token) || token in variantPhraseTokens)) ||
            (category in familyFoodVariants && token in familyVariantWords) ||
            (category == "корм" && token in familyPetDescription && token !in setOf("котят", "собак"))
    }.toSet() + if (category != null) setOf(category) else emptySet()
    return FamilySignature(category, context, words, core).takeIf { it.words.any { word -> word.any(Char::isLetter) } }
}

private data class ContextFamilyRule(val context: String, val first: Set<String>, val second: Set<String>)

private fun protectedFamilyWords(signature: FamilySignature): Set<String> =
    signature.words.filter { it in familyLineMarkers || it in familyWet || it in familyDry ||
        it in setOf("лечебный", "ветеринарный", "стерилизованных", "диетический", "гипоаллергенный", "без", "детский") }
        .mapTo(hashSetOf(), ::familyComparableWord)

private fun comparableWords(signature: FamilySignature): Set<String> =
    signature.words.mapTo(hashSetOf(), ::familyComparableWord)

private data class LearnedFamilyAnchor(
    val context: String,
    val words: Set<String>,
    val protectedWords: Set<String>,
    val observedExtras: Set<String>,
    val varyingExtras: Boolean,
)

/** Only titles supported by all original names can teach a new anchor.
 * Arbitrary custom labels remain presentation-only. */
private fun learnedFamilyAnchor(known: List<FamilySignature>, title: String?): LearnedFamilyAnchor? {
    if (known.size < 2) return null
    val context = known.first().context ?: return null
    if (known.any { it.context != context }) return null
    val protectedWords = protectedFamilyWords(known.first())
    if (known.any { protectedFamilyWords(it) != protectedWords }) return null
    val shared = known.map(::comparableWords).reduce { a, b -> a intersect b }
    val titleSignature = title?.takeIf { it.isNotBlank() }?.let { familySignature(FamilyCandidateItem("", it)) }
    val titleWords = titleSignature?.takeIf { it.context == context }?.let(::familyComparisonCore)
    val words = titleWords?.takeIf { it.size >= 2 && shared.containsAll(it) && it.containsAll(protectedWords) }
        ?: known.map(::familyComparisonCore).reduce { a, b -> a intersect b }
    if (words.size < 2 || !shared.containsAll(words) || !words.containsAll(protectedWords)) return null
    // Require a shared distinguishing name, not merely a product type or generic descriptor.
    val generic = (familyCategories.keys + familyGenericDescriptors + familyVariantWords + familyLineMarkers +
        familyWet + familyDry).mapTo(hashSetOf(), ::familyComparableWord)
    if (words.none { it !in generic && it.any(Char::isLetter) }) return null
    val extras = known.map { comparableWords(it) - words }
    return LearnedFamilyAnchor(context, words, protectedWords, extras.flatten().toSet(), extras.distinct().size >= 2)
}

private fun matchesLearnedAnchor(anchor: LearnedFamilyAnchor, signature: FamilySignature): Boolean {
    if (anchor.context != signature.context || protectedFamilyWords(signature) != anchor.protectedWords) return false
    val words = comparableWords(signature)
    if (!words.containsAll(anchor.words)) return false
    val extra = familyComparisonCore(signature) - anchor.words
    return extra.all { it in anchor.observedExtras }
}

/** Brand/context-specific unknown descriptors are learned only from repeated
 * confirmed alternatives, never from a single unrelated category. */
private fun learnedDescriptorRules(
    anchors: List<LearnedFamilyAnchor>,
): Map<Pair<String, Set<String>>, Set<String>> = anchors.filter { it.varyingExtras }
    .groupBy { it.context to it.words }
    .mapValues { (_, examples) -> examples.flatMap { it.observedExtras }.toSet() }


private fun contextualRule(first: FamilySignature, second: FamilySignature): ContextFamilyRule? {
    val context = first.context ?: return null
    if (context != second.context) return null
    val common = first.words intersect second.words
    if (common.count { it.any(Char::isLetter) } < 2) return null
    val left = first.words - common
    val right = second.words - common
    if (left == right || left.size > 1 || right.size > 1 ||
        (left + right).any { token -> token.any { !it.isLetter() } }) return null
    // Do not generalize across arbitrary brands: only a descriptor added/removed,
    // or a recognized flavor substitution is transferable.
    if ((left + right).any { it in familyLineMarkers || familyCategory(it) != null }) return null
    if (left.isNotEmpty() && right.isNotEmpty() && !(left + right).all(::isFamilyFlavor)) {
        val sharedCore = familyComparisonCore(first) intersect familyComparisonCore(second)
        if (sharedCore.size < 2 || protectedFamilyWords(first) != protectedFamilyWords(second)) return null
    }
    return if (left.sorted().joinToString(" ") < right.sorted().joinToString(" "))
        ContextFamilyRule(context, left, right) else ContextFamilyRule(context, right, left)
}

/** A single engine for the shared catalog and the administrator directory.
 * Scores describe rule strength, not a calibrated probability. */
internal data class FamilySuggestion(val key: String, val members: Set<String>, val score: Int, val reason: String)

internal fun familySuggestionLabel(suggestion: FamilySuggestion): String {
    val confidence = when {
        suggestion.score >= 90 -> "Высокое совпадение"
        suggestion.score >= 75 -> "Хорошее совпадение"
        else -> "Требуется проверка"
    }
    return "$confidence · ${suggestion.reason}"
}

internal fun familySuggestions(
    products: List<FamilyCandidateItem>,
    excluded: Set<String> = emptySet(),
    confirmed: Map<String, Set<String>> = emptyMap(),
    rejected: Set<Set<String>> = emptySet(),
    titles: Map<String, String> = emptyMap(),
): List<FamilySuggestion> {
    val available = products.distinctBy { it.key }.filterNot { it.key in excluded }
    val byKey = available.associateBy { it.key }
    val signatures = available.mapNotNull { item -> familySignature(item)?.let { item.key to it } }.toMap()
    val byWords = signatures.entries.groupBy({ it.value.words }, { it.key })
    val byCore = signatures.entries.filter { (_, signature) ->
        signature.context != null && (signature.core.count { it.any(Char::isLetter) } >= 2 ||
            (signature.category in familyFreshProduce && signature.core == setOf(signature.category))) &&
            (signature.category != "корм" || signature.core.count { it !in setOf("корм", "корма", "влажный", "сухой") } >= 1)
    }.groupBy({ it.value.context to familyComparisonCore(it.value) }, { it.key })
    val result = mutableMapOf<Set<String>, FamilySuggestion>()
    val orderedRejections = rejected.sortedWith(compareBy<Set<String>> { it.size }.thenBy { it.sorted().joinToString("|") })
    val owner = confirmed.values.flatMap { group -> group.map { it to group } }.toMap()
    fun propose(key: String, raw: Collection<String>, score: Int, reason: String) {
        val original = expandedFamilySelection(confirmed, raw.filter { it in byKey }.toSet())
        if (original.size !in 2..100 || original.any { it !in byKey }) return
        val pending = ArrayDeque<Set<String>>()
        val visited = hashSetOf<Set<String>>()
        pending.add(original)
        while (pending.isNotEmpty() && visited.size < 64) {
            val members = pending.removeFirst()
            if (members.size < 2 || !visited.add(members) || confirmed.values.any { it.containsAll(members) }) continue
            val conflict = orderedRejections.firstOrNull { members.containsAll(it) }
            if (conflict != null) {
                // A rejected combination does not ban any constituent product.
                // Confirmed families are indivisible while generating proposals.
                for (member in conflict.sorted().take(12)) {
                    val alternative = members - (owner[member] ?: setOf(member))
                    if (alternative.size >= 2) pending.add(alternative)
                }
                continue
            }
            val old = result[members]
            if (old == null || score > old.score) {
                val uniqueKey = key + ":" + members.sorted().joinToString("|")
                result[members] = FamilySuggestion(uniqueKey, members, score, reason)
            }
        }
    }

    available.mapNotNull { item -> productFamilyCandidateKey(item.name, item.pack, item.weighted)?.let { it to item.key } }
        .groupBy({ it.first }, { it.second }).forEach { (key, members) ->
            propose("exact:$key", members, 95, "Совпадает нормализованное название")
        }
    byCore.forEach { (key, members) ->
        propose("core:" + key.first + ":" + key.second.sorted().joinToString(" "), members, 85,
            "Одна линейка, разные вкусы или фасовки")
    }
    // A one-letter typo in a long token, with the remaining words and category identical.
    val typoIndex = mutableMapOf<Pair<String, Set<String>>, MutableSet<String>>()
    for ((key, signature) in signatures) {
        val context = signature.context ?: continue
        if (signature.core.size < 3) continue
        for (word in signature.core.filter { it.length >= 5 && it.all(Char::isLetter) && it != signature.category && it !in familyLineMarkers }) {
            for (index in word.indices) {
                val reduced = signature.core - word + ("~" + word.removeRange(index, index + 1))
                typoIndex.getOrPut(context to reduced) { linkedSetOf() }.add(key)
            }
        }
    }
    for ((key, members) in typoIndex) {
        if (members.size in 2..10) propose("typo:" + key.first + ":" + key.second.sorted().joinToString(" "),
            members, 65, "Возможная опечатка в названии")
    }

    val evidence = mutableMapOf<ContextFamilyRule, MutableSet<String>>()
    val anchors = confirmed.mapNotNull { (key, members) ->
        if (members.any { it !in signatures }) null else learnedFamilyAnchor(members.mapNotNull(signatures::get), titles[key])?.let { key to it }
    }.toMap()
    val descriptorRules = learnedDescriptorRules(anchors.values.toList())
    for ((family, members) in confirmed.toSortedMap()) {
        val known = members.mapNotNull(signatures::get).distinct()
        val matching = known.flatMap { signature ->
            byWords[signature.words].orEmpty() + byCore[signature.context to familyComparisonCore(signature)].orEmpty()
        }
        propose("learned-family:$family", members + matching, 100, "Совпадает с подтверждённой группой")
        anchors[family]?.let { anchor ->
            val knownExtras = descriptorRules[anchor.context to anchor.words].orEmpty()
            val candidates = signatures.filterValues { signature ->
                matchesLearnedAnchor(anchor.copy(observedExtras = anchor.observedExtras + knownExtras), signature)
            }.keys
            propose("learned-title:$family", members + candidates, 94, "Подтверждённое название и признаки семейства")
        }
        for (index in known.indices) for (other in index + 1 until known.size) {
            val rule = contextualRule(known[index], known[other]) ?: continue
            evidence.getOrPut(rule) { mutableSetOf() }.add(family)
        }
    }
    for ((rule, families) in evidence) {
        if (families.size < 2) continue
        for ((key, signature) in signatures) {
            if (signature.context != rule.context || !signature.words.containsAll(rule.first) ||
                signature.words.any { it in rule.second }) continue
            val common = signature.words - rule.first
            if (common.count { it.any(Char::isLetter) } < 2) continue
            val matching = byWords[common + rule.second].orEmpty().filter { other ->
                signatures[other]?.let { it.context == rule.context && protectedFamilyWords(it) == protectedFamilyWords(signature) } == true
            }
            if (matching.isEmpty()) continue
            propose("learned-pattern:" + rule.context + ":" + signature.words.sorted().joinToString(" ") + ":" +
                rule.first.sorted().joinToString(" ") + ":" + rule.second.sorted().joinToString(" "),
                listOf(key) + matching, 80, "Повторяющийся подтверждённый паттерн категории")
        }
    }
    val ordered = result.values.sortedWith(compareByDescending<FamilySuggestion> { it.score }
        .thenByDescending { it.members.size }.thenBy { it.key })
    return ordered.filter { candidate -> ordered.none { other -> other.members.size > candidate.members.size &&
        other.score >= candidate.score && other.members.containsAll(candidate.members) } }
}

internal fun productFamilySuggestions(
    rows: List<ProductSearchRow>,
    excluded: Set<String> = emptySet(),
    confirmed: Map<String, Set<String>> = emptyMap(),
    rejected: Set<Set<String>> = emptySet(),
    titles: Map<String, String> = emptyMap(),
): List<FamilySuggestion> = familySuggestions(rows.mapNotNull { row ->
    val name = row.custom?.name ?: row.lenta?.name ?: row.magnit?.name ?: return@mapNotNull null
    FamilyCandidateItem(row.key, name, row.lenta?.pack.orEmpty(),
        row.custom?.isWeighted == true || row.lenta?.isWeighted == true || row.magnit?.isWeighted == true)
}, excluded, confirmed, rejected, titles)

internal fun productFamilyCandidates(
    rows: List<ProductSearchRow>,
    excluded: Set<String> = emptySet(),
    confirmed: Map<String, Set<String>> = emptyMap(),
    rejected: Set<Set<String>> = emptySet(),
    titles: Map<String, String> = emptyMap(),
): Map<String, List<ProductSearchRow>> {
    val byKey = rows.associateBy { it.key }
    return productFamilySuggestions(rows, excluded, confirmed, rejected, titles).associate { suggestion ->
        suggestion.key to suggestion.members.mapNotNull(byKey::get)
    }
}

/** Confirmed groups are independent from catalog identities and never redirect purchases. */
internal class ProductFamilyPreferences(context: android.content.Context) {
    private val preferences = context.applicationContext.getSharedPreferences("product_families_v1", android.content.Context.MODE_PRIVATE)
    fun read(): Map<String, Set<String>> = preferences.all.mapNotNull { (key, value) ->
        val members = (value as? Set<*>)?.filterIsInstance<String>()?.toSet().orEmpty()
        if (key.startsWith("family:") && members.size >= 2) key to members else null
    }.toMap()
    fun readExcluded(): Set<String> = preferences.getStringSet("excluded_members", emptySet()).orEmpty().toSet()
    fun readPersonalRejected(): Set<Set<String>> = preferences.getString("guest_rejected", null)?.let {
        runCatching { com.mok.buylist.cloud.decodePendingFamilies(it).toSet() }.getOrNull()
    }.orEmpty()
    fun savePersonalRejected(rejected: Set<Set<String>>) {
        preferences.edit().putString("guest_rejected", com.mok.buylist.cloud.encodePendingFamilies(rejected.toList())).apply()
    }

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
