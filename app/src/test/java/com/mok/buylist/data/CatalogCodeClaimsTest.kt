package com.mok.buylist.data

import org.junit.Assert.*
import org.junit.Test

class CatalogCodeClaimsTest {
    private val code = "4607078115627"
    private val padded = "04607078115627"

    @Test fun equivalentTombstoneSuppressesPrimaryAndOlderClaim() {
        assertTrue(activeCatalogCodes(code, listOf(CatalogCodeClaim(code, 1, false),
            CatalogCodeClaim(padded, 2, true))).isEmpty())
        assertTrue(activeCatalogCodes(padded, listOf(CatalogCodeClaim(code, 1, true))).isEmpty())
    }

    @Test fun explicitNewClaimRestoresOwnershipButDeletionWinsAtEqualRevision() {
        assertEquals(setOf(code), activeCatalogCodes(padded, listOf(CatalogCodeClaim(padded, 2, true),
            CatalogCodeClaim(code, 3, false))))
        assertTrue(activeCatalogCodes(code, listOf(CatalogCodeClaim(code, 2, false),
            CatalogCodeClaim(padded, 2, true))).isEmpty())
    }

    @Test fun scannerAndReceiptIndexRespectSameTombstone() {
        val product = CustomProduct("id", "Молоко", code, 1)
        val claim = CustomProductBarcode("id", padded, 2, true)
        val index = CatalogBarcodeIndex(listOf(product), emptyList(), listOf(claim), emptyList())
        assertTrue(index.codes("custom:id").isEmpty())
        assertTrue(index.exact(code).isEmpty())
        assertFalse(index.searchMatches("custom:id", code))
    }
}
