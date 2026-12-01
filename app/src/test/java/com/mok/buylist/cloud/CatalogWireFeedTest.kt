package com.mok.buylist.cloud

import com.mok.buylist.data.CustomProduct
import com.mok.buylist.data.CustomProductBarcode
import com.mok.buylist.data.ShoppingStore
import com.mok.buylist.data.StoreProduct
import com.mok.buylist.sync.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CatalogWireFeedTest {
    private val first = Snapshot(
        customProducts = listOf(CustomProduct("a", "Молоко", "4607078115610", 1), CustomProduct("b", "Хлеб", "", 1)),
        customProductBarcodes = listOf(CustomProductBarcode("a", "4607078115610", 1)),
        stores = listOf(ShoppingStore("shop", "Магазин", updatedAt = 1)),
        storeProducts = listOf(StoreProduct("shop", "custom:a", 100, 1))
    )
    private val next = first.copy(
        customProducts = listOf(first.customProducts.first().copy(name = "Молоко 1 л", updatedAt = 2)),
        customProductBarcodes = listOf(first.customProductBarcodes.single().copy(deleted = true, updatedAt = 2)),
        storeProducts = listOf(first.storeProducts.single().copy(priceKopecks = 200, updatedAt = 2)),
        tombs = listOf(SyncTomb(TombKind.PRODUCT, "123", 2))
    )
    private fun feed(before: CatalogRemote, after: CatalogRemote, patch: JsonObject, revision: Long = after.revision) =
        buildJsonObject {
            put("mode", "delta"); put("revision", after.revision); put("digest", after.digest)
            put("patches", buildJsonArray { add(buildJsonObject {
                put("revision", revision); put("base_digest", before.digest); put("digest", after.digest); put("patch", patch)
            }) })
        }

    @Test fun exactPatchRestoresSnapshotAndRemovals() {
        val patch = catalogWirePatch(first, next)
        assertEquals(next, applyCatalogWirePatch(first, patch))
        val base = CatalogRemote(4, encodeCatalogWire(first))
        val updated = CatalogRemote(5, encodeCatalogWire(next))
        assertEquals(updated, acceptCatalogFeed(base, feed(base, updated, patch)))
    }
    @Test fun privateItemsDoNotEnterPatch() {
        val private = next.copy(items = listOf(SyncItem("Private", 1, 1, false, "owner")))
        assertEquals(catalogWirePatch(first, next), catalogWirePatch(first, private))
    }
    @Test fun missingRevisionAndInvalidDigestAreRejected() {
        val base = CatalogRemote(4, encodeCatalogWire(first))
        val updated = CatalogRemote(5, encodeCatalogWire(next))
        val patch = catalogWirePatch(first, next)
        assertTrue(runCatching { acceptCatalogFeed(base, feed(base, updated, patch, 6)) }.isFailure)
        assertTrue(runCatching { acceptCatalogFeed(base, feed(base, updated.copy(payload = base.payload), patch)) }.isFailure)
    }
    @Test fun unchangedUsesVerifiedCache() {
        val base = CatalogRemote(4, encodeCatalogWire(first))
        val response = buildJsonObject { put("mode", "unchanged"); put("revision", 4); put("digest", base.digest) }
        assertEquals(base, acceptCatalogFeed(base, response))
        assertTrue(runCatching { acceptCatalogFeed(null, response) }.isFailure)
    }
}
