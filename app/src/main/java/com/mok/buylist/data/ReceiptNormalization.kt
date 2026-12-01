package com.mok.buylist.data

/** Verified seller aliases; only exact normalized names, never fuzzy legal-entity guessing. */
private val redWhiteNames = setOf(
    "общество с ограниченной ответственностью альфа м", "ооо альфа м", "альфа м",
    "красное белое", "красное и белое", "кб",
)

internal fun receiptStoreBrand(seller: String): String? =
    if (receiptNameKey(seller) in redWhiteNames) "Красное & Белое" else null

/** Каноническая подпись известной сети, без изменения исходного имени и ID магазина. */
internal fun receiptStoreDisplayName(name: String): String = receiptStoreBrand(name) ?: name

internal fun receiptStoreDisplayName(seller: String, selectedStore: ShoppingStore?): String =
    receiptStoreDisplayName(selectedStore?.name ?: seller)

internal fun resolveReceiptStore(seller: String, stores: List<ShoppingStore>): ShoppingStore? {
    val active = stores.filterNot { it.deleted }
    val brand = receiptStoreBrand(seller)
    if (brand != null) {
        return active.firstOrNull { receiptNameKey(it.name) == receiptNameKey(brand) }
            ?: active.filter { receiptNameKey(it.name) in redWhiteNames }.singleOrNull()
    }
    return active.filter { receiptNameKey(it.name) == receiptNameKey(seller) }.singleOrNull()
}

/** Numeric article prefixes are confirmed for this seller only. Raw receipt remains unchanged. */
internal fun normalizedReceiptItemName(seller: String, raw: String): String {
    val name = raw.trim().replace(Regex("""\s+"""), " ")
    if (receiptStoreBrand(seller) == null) return name
    val article = Regex("""^[0-9]{4,8}\s+(?=\p{L})""")
    val cleaned = name.replaceFirst(article, "")
    if (cleaned == name) return name
    if (Regex("""^(г|кг|мл|л|шт|см|мм|g|kg|ml|l)(?=\s|\.|$)""", RegexOption.IGNORE_CASE).containsMatchIn(cleaned))
        return name
    return cleaned.ifBlank { name }
}

/** Cloud mappings take precedence only if their target still exists and is active. */
internal fun resolveReceiptStoreAlias(seller: String, stores: List<ShoppingStore>, mappedId: String?): ShoppingStore? =
    if (mappedId != null) stores.firstOrNull { it.id == mappedId && !it.deleted }
    else resolveReceiptStore(seller, stores)
