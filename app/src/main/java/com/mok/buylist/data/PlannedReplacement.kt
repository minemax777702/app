package com.mok.buylist.data

/** A new identity needs a new list key, and a new row for synchronization. */
internal fun plannedReplacement(original: ShoppingItem, targetKey: String, name: String, weighted: Boolean,
    storeId: String, at: Long, author: String): ShoppingItem {
    require(!original.deleted && original.nameKey != targetKey)
    require(targetKey.startsWith("custom:") || targetKey.startsWith("lenta:"))
    val wasWeighted = original.weightGrams != null
    return ShoppingItem(
        name = normalizeName(name),
        nameKey = targetKey,
        createdAt = at,
        updatedAt = at,
        authorId = author,
        quantity = if (!weighted && !wasWeighted) original.quantity.coerceIn(1, 999) else 1,
        productId = if (targetKey.startsWith("lenta:")) targetKey.removePrefix("lenta:").toLong() else 0,
        customProductId = if (targetKey.startsWith("custom:")) targetKey.removePrefix("custom:") else "",
        weightGrams = if (weighted) original.weightGrams ?: 1000 else null,
        plannedStoreId = storeId,
        plannedStoreAt = at,
    )
}
