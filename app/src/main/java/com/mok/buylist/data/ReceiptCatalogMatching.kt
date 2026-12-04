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
)

internal data class ReceiptCatalogMatch(
    val options: List<ReceiptCatalogOption>,
    val suggested: String? = null,
    val lookupFailed: Boolean = false,
)

internal const val RECEIPT_NEW_PRODUCT = "@new"

private val weightLabel = Regex("""(?iu)(?:[\s,;()\-]+)(?:весов\p{L}*|развес\p{L}*|на\s+вес|вес\.?)\s*[\s,;.)]*$""")
private val kilogramLabel = Regex("""(?iu)(?:[\s,;()\-]+)(?:за\s+)?1(?:[.,]0+)?\s*(?:кг|kg)\s*[\s,;.)]*$""")
private val packMeasure = Regex("""(?iu)(?<![\p{L}\p{N}.,])(\d+(?:[.,]\d+)?)\s*(кг|kg|г|гр\.?|g|мл|ml|л|l)(?![\p{L}\p{N}])""")

/** Strip a per-kg sales label only when the fiscal unit and catalog unit are
 * compatible. Never strip a fixed pack, flavor, brand, or fat percentage. */
internal fun receiptCatalogName(name: String, weighted: Boolean): String {
    var value = name.trim().lowercase(Locale.ROOT).replace('ё', 'е')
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

internal fun receiptCatalogSearchQuery(line: ReceiptLine): String =
    if (line.weighted) line.name.trim().replace(weightLabel, "").replace(kilogramLabel, "").trim()
    else line.name.trim()

internal fun receiptCatalogMatch(line: ReceiptLine, candidates: List<ReceiptCatalogOption>): ReceiptCatalogMatch {
    val name = receiptCatalogName(line.name, line.weighted)
    val code = line.barcode.trim().takeIf(::validProductBarcode)
    val compatible = candidates.distinctBy { it.key }.filter { it.weighted == line.weighted }
    val barcodeMatches = code?.let { value -> compatible.filter { row -> row.codes.any { barcodeMatches(it, value) } } }.orEmpty()
    val matches = if (barcodeMatches.isNotEmpty()) barcodeMatches else compatible.filter { row ->
        row.storeLinked && (code == null || row.codes.isEmpty()) &&
            receiptCatalogName(row.name, line.weighted) == name &&
            // The provider may put pack information in a separate field.
            (line.weighted || row.pack.isBlank() || !packMeasure.containsMatchIn(row.pack) ||
                receiptCatalogName(row.name + " " + row.pack, false) == name ||
                receiptCatalogName(row.name, false).contains(receiptCatalogName(row.pack, false)))
    }
    if (matches.isEmpty()) return ReceiptCatalogMatch(emptyList())
    val ordered = matches.sortedWith(compareByDescending<ReceiptCatalogOption> { it.official }
        .thenByDescending { it.price == line.price }.thenBy { it.key })
    if (ordered.size == 1) return ReceiptCatalogMatch(ordered, ordered.single().key)
    val priced = ordered.filter { it.price == line.price }
    val chosen = when {
        barcodeMatches.isNotEmpty() -> {
            val inStore = ordered.filter { it.storeLinked }
            inStore.singleOrNull() ?: inStore.filter { it.price == line.price }.singleOrNull()
        }
        // A provider card wins over an unpriced receipt-created duplicate,
        // but two provider articles are never treated as the same item.
        priced.size == 1 -> priced.single()
        else -> null
    }
    return ReceiptCatalogMatch(ordered, chosen?.key)
}

/** The preview does not save products or purchases. */
internal data class ReceiptCatalogPlan(
    val receiptKey: String,
    val store: String,
    val units: Map<Int, Int>,
    val lines: List<ReceiptCatalogMatch>,
)
