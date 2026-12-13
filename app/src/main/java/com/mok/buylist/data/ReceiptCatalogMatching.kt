package com.mok.buylist.data

import com.mok.buylist.sync.barcodeMatches
import java.math.BigDecimal
import java.util.Locale

/** Identity matching is deliberately stricter than product-family matching.
 * A receipt price is evidence, never an identity. */
internal data class ReceiptCatalogOption(
    val key: String,
    val name: String,
    val weighted: Boolean?,
    val price: Long?,
    val codes: Set<String> = emptySet(),
    val storeLinked: Boolean = true,
    val official: Boolean = false,
    val pack: String = "",
    val lenta: LentaProduct? = null,
    val magnit: MagnitProduct? = null,
    /** Local verified UUID. Network-only candidates retain their provider key. */
    val productUuid: String? = null,
)

internal data class ReceiptCatalogMatch(
    val options: List<ReceiptCatalogOption>,
    val suggested: String? = null,
    val lookupFailed: Boolean = false,
    val allowCreate: Boolean = options.isEmpty(),
)

internal const val RECEIPT_NEW_PRODUCT = "@new"

private val weightLabel = Regex("""(?iu)(?:[\s,;()\-]+)(?:весов\p{L}*|развес\p{L}*|на\s+вес|вес\.?)\s*[\s,;.)]*$""")
private val kilogramLabel = Regex("""(?iu)(?:[\s,;()\-]+)(?:за\s+)?1(?:[.,]0+)?\s*(?:кг|kg)\s*[\s,;.)]*$""")
private val packMeasure = Regex("""(?iu)(?<![\p{L}\p{N}.,])(\d+(?:[.,]\d+)?)\s*(кг|kg|г|гр\.?|g|мл|ml|л|l)(?![\p{L}\p{N}])""")

/** Strip a per-kg sales label only when the fiscal unit and catalog unit are
 * compatible. Never strip a fixed pack, flavor, brand, or fat percentage. */
internal fun receiptCatalogName(name: String, weighted: Boolean): String {
    var value = name.trim().lowercase(Locale.ROOT).replace('ё', 'е')
    // The supplier and retail catalogs use both Кишмиш and Киш-Миш.
    // Normalize only this orthographic variant, never color or cultivar.
    value = value.replace(Regex("""(?iu)(?<![\p{L}\p{N}])киш[\s\p{Pd}]+миш(?![\p{L}\p{N}])"""), "кишмиш")
    if (weighted) {
        repeat(2) { value = value.replace(weightLabel, "").replace(kilogramLabel, "").trim() }
    }
    value = packMeasure.replace(value) { match ->
        val amount = match.groupValues[1].replace(',', '.').toBigDecimalOrNull()
        val unit = match.groupValues[2].lowercase(Locale.ROOT)
        if (amount == null) match.value else {
            val multiplier = if (unit in setOf("кг", "kg", "л", "l")) BigDecimal(1000) else BigDecimal.ONE
            val normalized = amount.multiply(multiplier).stripTrailingZeros().toPlainString()
            val suffix = if (unit in setOf("л", "l", "мл", "ml")) "ml" else "g"
            " " + normalized + suffix + " "
        }
    }
    // Preserve fractional numbers: 2,5% and 25% are not the same.
    return value.replace(Regex("""(?<=\d),(?=\d)"""), ".")
        .replace(Regex("""[^\p{L}\p{N}.%]+"""), " ").trim().trimEnd('.')
}

internal fun receiptCatalogSearchQuery(line: ReceiptLine): String {
    var query = line.name.trim()
    if (line.weighted) repeat(2) {
        query = query.replace(weightLabel, "").replace(kilogramLabel, "").trim()
    }
    return query
}

/** Retrieval queries are deliberately broader than identity matching. A short
 * search finds articles even when the provider indexes a different word order.
 * The full fiscal line is always used to validate the returned article. */
internal fun receiptCatalogSearchQueries(line: ReceiptLine): List<String> {
    val full = receiptCatalogSearchQuery(line).take(200).trim()
    if (full.length < 2) return emptyList()
    val words = Regex("""[\p{L}\p{N}]+""").findAll(full).map { it.value }.toList()
    val alternatives = buildList {
        add(full)
        if (line.weighted && words.size > 1) {
            add(words.take(2).joinToString(" "))
            add(words.drop(1).joinToString(" "))
            add(words.first() + " " + words.last())
            add(words.drop(1).maxByOrNull { it.length }.orEmpty())
        }
        if (line.weighted) {
            val variant = full.replace(Regex("(?iu)киш[\\s\\p{Pd}]*миш"), "киш-миш")
            add(variant)
            if (words.size > 1) add(words.first())
        }
    }
    return alternatives.filter { it.length in 2..200 }.distinctBy { it.lowercase(Locale.ROOT) }
}

internal data class ReceiptCatalogLookup(val options: List<ReceiptCatalogOption>, val failed: Boolean)

/** A provider may return the same article on several pages. Merge confirmed
 * codes, but retain contradictory units or UUIDs as separate evidence. */
internal class CatalogCandidateAccumulator {
    private val rows = linkedMapOf<Triple<String, Boolean?, String?>, ReceiptCatalogOption>()
    val size: Int get() = rows.size
    fun add(option: ReceiptCatalogOption) {
        val key = Triple(option.key, option.weighted, option.productUuid)
        val previous = rows[key]
        rows[key] = if (previous == null) option else {
            val primary = if (option.lenta != null || option.magnit != null) option else previous
            primary.copy(codes = previous.codes + option.codes,
                storeLinked = previous.storeLinked || option.storeLinked,
                official = previous.official || option.official)
        }
    }
    fun options(): List<ReceiptCatalogOption> = rows.values.toList()
}

/** A complete search with exact matches may stop; incomplete pages never
 * authorize an automatic merge. Search failures stay retryable. */
internal suspend fun lookupReceiptCatalog(
    line: ReceiptLine,
    searchBarcode: Boolean,
    search: suspend (String) -> List<ReceiptCatalogOption>?,
): ReceiptCatalogLookup {
    val code = line.barcode.trim().takeIf(::validProductBarcode).takeIf { searchBarcode }
    val queries = (listOfNotNull(code) + receiptCatalogSearchQueries(line)).distinct()
    val options = CatalogCandidateAccumulator()
    var completed = false
    var failed = false
    for (query in queries) {
        val page = search(query)
        if (page == null) {
            failed = true
            continue
        }
        completed = true
        // Retain contradictory identity evidence across provider pages.
        page.forEach(options::add)
        val exact = receiptCatalogMatch(line, options.options())
        val official = exact.options.filter { it.official }
        if (official.size > 1 || (official.size == 1 &&
                (code != null && official.single().codes.any { barcodeMatches(it, code) } ||
                    !line.weighted || queries.size == 1 || query != queries.first()))) {
            // For a weighted name with alternate word orders, check at least
            // one additional complete query before accepting a single result.
            // A confirmed barcode or already ambiguous result needs no extra lookup.
            return ReceiptCatalogLookup(options.options(), failed)
        }
    }
    return ReceiptCatalogLookup(options.options(), failed || !completed)
}

/** Word order may differ between fiscal and storefront labels for weighted goods.
 * Compare the complete token multiset, never a partial name or just the fruit type. */
internal fun receiptCatalogNamesMatch(first: String, second: String, weighted: Boolean): Boolean {
    val a = receiptCatalogName(first, weighted)
    val b = receiptCatalogName(second, weighted)
    return a.isNotBlank() && (a == b || (weighted && a.split(' ').sorted() == b.split(' ').sorted()))
}

/** A receipt-created name match is not proof that the provider article has been found. */
internal fun shouldLookupReceiptCatalog(line: ReceiptLine, match: ReceiptCatalogMatch): Boolean {
    if (match.options.isEmpty()) return match.allowCreate
    val official = match.options.filter { it.official && it.storeLinked }
    return official.size != 1 || official.single().price == null ||
        match.suggested != official.single().key
}

internal fun receiptCatalogMatch(line: ReceiptLine, candidates: List<ReceiptCatalogOption>): ReceiptCatalogMatch {
    val name = receiptCatalogName(line.name, line.weighted)
    val code = line.barcode.trim().takeIf(::validProductBarcode)
    fun matchesName(row: ReceiptCatalogOption): Boolean =
        row.storeLinked && (code == null || row.codes.isEmpty()) &&
            (receiptCatalogNamesMatch(row.name, line.name, line.weighted) &&
                (line.weighted || row.pack.isBlank() || !packMeasure.containsMatchIn(row.pack) ||
                    receiptCatalogName(row.name, false).contains(receiptCatalogName(row.pack, false))) ||
                (!line.weighted && row.pack.isNotBlank() && receiptCatalogName(row.name + " " + row.pack, false) == name))
    val groups = candidates.groupBy { it.key }
    // A provider key cannot establish identity if its unit or verified UUID contradicts itself.
    val conflict = groups.values.any { rows ->
        val inconsistent = rows.mapNotNull { it.weighted }.distinct().size > 1 ||
            rows.mapNotNull { it.productUuid }.distinct().size > 1
        inconsistent && rows.any { row ->
            (code != null && row.codes.any { barcodeMatches(it, code) }) ||
                (row.weighted == line.weighted && matchesName(row))
        }
    }
    if (conflict) return ReceiptCatalogMatch(emptyList(), allowCreate = false)
    val all = groups.values.map { rows ->
        // The live provider result must not be hidden by an unpriced local copy.
        val primary = rows.firstOrNull { it.lenta != null || it.magnit != null }
            ?: rows.first()
        primary.copy(codes = rows.flatMap { it.codes }.toSet(),
            storeLinked = rows.any { it.storeLinked },
            official = rows.any { it.official },
            productUuid = rows.mapNotNull { it.productUuid }.distinct().singleOrNull())
    }
    val compatible = all.filter { it.weighted == line.weighted }
    val knownCode = code?.let { value -> all.filter { row -> row.codes.any { barcodeMatches(it, value) } } }.orEmpty()
    val barcodeMatches = knownCode.filter { it.weighted == line.weighted }
    if (knownCode.isNotEmpty() && barcodeMatches.isEmpty()) return ReceiptCatalogMatch(emptyList(), allowCreate = false)
    val matches = if (barcodeMatches.isNotEmpty()) barcodeMatches else compatible.filter(::matchesName)
    if (matches.isEmpty()) return ReceiptCatalogMatch(emptyList())
    val ordered = matches.sortedWith(compareByDescending<ReceiptCatalogOption> { it.official }
        .thenByDescending { it.price == line.price }.thenBy { it.key })
    if (ordered.size == 1) return ReceiptCatalogMatch(ordered, ordered.single().key)
    val chosen = when {
        // Several compatible claims for the same GTIN are a conflict, not a price comparison.
        barcodeMatches.isNotEmpty() -> null
        // A provider card wins over an unpriced receipt-created duplicate,
        // but two provider articles are never treated as the same item.
        ordered.any { it.official } && ordered.any { !it.official } ->
            ordered.filter { it.official }.singleOrNull()
                ?.takeIf { code == null }
        else -> null
    }
    return ReceiptCatalogMatch(ordered, chosen?.key)
}

/** These are suggestions for a human, never automatic identity matches.
 * Price can break a tie between similar names; it cannot create a match alone. */
internal fun receiptCatalogReview(line: ReceiptLine, candidates: List<ReceiptCatalogOption>): ReceiptCatalogMatch {
    val exact = receiptCatalogMatch(line, candidates)
    if (!exact.allowCreate && (exact.options.isEmpty() || exact.options.any { it.official })) return exact
    val text = receiptCatalogName(line.name, line.weighted)
    val words = text.split(" ").filter { it.length >= 3 && it.any(Char::isLetter) }.toSet()
    if (words.isEmpty()) return exact
    val similar = candidates.distinctBy { it.key }.filter { row ->
        if (!row.storeLinked || row.weighted != line.weighted) return@filter false
        val candidate = receiptCatalogName(row.name, line.weighted)
        val candidateWords = candidate.split(" ").filter { it.length >= 3 && it.any(Char::isLetter) }.toSet()
        val shared = words intersect candidateWords
        val all = words + candidateWords
        candidate == text || (shared.isNotEmpty() &&
            (shared.size * 3 >= all.size * 2 || (row.price == line.price && shared.size * 2 >= all.size)))
    }.sortedWith(compareByDescending<ReceiptCatalogOption> { it.price == line.price }
        .thenByDescending { it.official }.thenBy { it.name }).take(20)
    val officialSimilar = similar.filter { it.official && exact.options.none { exactRow -> exactRow.key == it.key } }
    if (exact.options.isNotEmpty()) {
        // An existing receipt-only card must not hide possible provider matches.
        return if (officialSimilar.isEmpty()) exact else ReceiptCatalogMatch(
            (exact.options + officialSimilar).distinctBy { it.key }, allowCreate = false)
    }
    return if (similar.isEmpty()) exact else ReceiptCatalogMatch(similar, allowCreate = true)
}

/** The preview does not save products or purchases. */
internal data class ReceiptCatalogPlan(
    val receiptKey: String,
    val store: String,
    val units: Map<Int, Int>,
    val lines: List<ReceiptCatalogMatch>,
    val lentaAddress: String = "",
    val magnitOutlet: String = "",
    val account: String? = null,
)
