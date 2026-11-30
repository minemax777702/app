package com.mok.buylist.data

import org.junit.Assert.*
import org.junit.Test

class CatalogBarcodeIndexTest {
    private val code = "4607078115610"

    @Test fun deletedOwnerDoesNotReserveBarcode() {
        val old = CustomProduct("old", "Старый товар", code, 1, deleted = true)
        val current = CustomProduct("new", "Молоко", "", 2)
        val index = CatalogBarcodeIndex(listOf(old, current), emptyList(),
            listOf(CustomProductBarcode("old", code)), emptyList())
        assertTrue(index.exact(code).isEmpty())
    }

    @Test fun activeOwnerRemainsAvailableWithoutStoreAndDeletedAliasIsNotResurrected() {
        val current = CustomProduct("milk", "Молоко", code, 1)
        val index = CatalogBarcodeIndex(listOf(current), emptyList(), emptyList(), emptyList())
        assertEquals(listOf("custom:milk"), index.exact(code))
        assertTrue(index.searchMatches("custom:milk", code))
        val deleted = CatalogBarcodeIndex(listOf(current), emptyList(),
            listOf(CustomProductBarcode("milk", code, 2, deleted = true)), emptyList())
        assertTrue(deleted.exact(code).isEmpty())
    }

    @Test fun sameProductAcrossCatalogsReusesCanonicalKeyButConflictIsRejected() {
        val lenta = listOf(LentaProduct(7, "Молоко", "", "", "", "", code, ""))
        val own = listOf(CustomProduct("milk", "Молоко", code, 1))
        val index = CatalogBarcodeIndex(own, lenta, emptyList(), emptyList())
        val matches = index.exact(code)
        assertEquals("lenta:7", uniqueBarcodeProductKey(matches,
            sharedCatalogIdentities(lenta, own, emptyList(), emptyList())))
        assertNull(uniqueBarcodeProductKey(matches, emptyMap()))
    }
}
