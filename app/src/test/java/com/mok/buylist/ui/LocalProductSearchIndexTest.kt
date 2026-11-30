package com.mok.buylist.ui

import com.mok.buylist.data.CustomProduct
import com.mok.buylist.data.CustomProductBarcode
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalProductSearchIndexTest {
    private val code = "4607078115610"
    private val milk = CustomProduct("milk", "Молоко 1,4 л", code, 10L)
    private val bread = CustomProduct("bread", "Хлеб", "", 10L)

    @Test fun sameProductsFoundByNameAndLegacyBarcode() {
        val index = LocalProductSearchIndex(listOf(milk, bread), emptyList())
        assertEquals(listOf(milk), index.search("молоко"))
        assertEquals(listOf(milk), index.search(code))
        assertEquals(listOf(milk, bread), index.search("", showAllWhenBlank = true))
        assertEquals(emptyList<CustomProduct>(), index.search(""))
    }

    @Test fun deletedAliasesDoNotResurrectLegacyBarcode() {
        val index = LocalProductSearchIndex(listOf(milk, bread), listOf(
            CustomProductBarcode("milk", code, deleted = true),
            CustomProductBarcode("bread", code),
        ))
        assertEquals(listOf(bread), index.search(code))
    }
}
