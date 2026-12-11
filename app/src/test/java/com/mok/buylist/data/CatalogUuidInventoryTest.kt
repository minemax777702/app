package com.mok.buylist.data

import com.mok.buylist.sync.Snapshot
import com.mok.buylist.sync.SyncArchive
import com.mok.buylist.sync.SyncItem
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class CatalogUuidInventoryTest {
    @Test fun stableIdsPreserveCustomUuidWithoutMergingEqualNames() {
        val manual = "a22d1e8a-0acd-4bea-9e44-a30d27e7d0cd"
        val magnit = magnitCatalogId("123")
        val snapshot = Snapshot(customProducts = listOf(
            CustomProduct(manual, "Яблоки", updatedAt = 1),
            CustomProduct(magnit, "Яблоки", updatedAt = 1)
        ))
        val first = catalogUuidInventory(snapshot)
        assertEquals(UUID.fromString(manual), first.ids[customKey(manual)])
        assertEquals(UUID.fromString(magnit), first.ids[customKey(magnit)])
        assertNotEquals(first.ids[customKey(manual)], first.ids[customKey(magnit)])
        assertEquals(first, catalogUuidInventory(snapshot.copy(customProducts = snapshot.customProducts.reversed())))
        assertEquals(UUID.fromString("68722525-1885-3fb1-a66c-885e754eb23d"), candidateCatalogUuid("lenta:123"))
        assertNotEquals(candidateCatalogUuid("lenta:123"), candidateCatalogUuid("custom:$magnit"))
        assertNull(candidateCatalogUuid("lenta:0123"))
        assertTrue(first.readyForReferenceMigration)
    }

    @Test fun historicalReferencesAndConflictingUuidAreNotSilentlyDiscarded() {
        val manual = "a22d1e8a-0acd-4bea-9e44-a30d27e7d0cd"
        val event = PurchaseEvent("event", 7, "Молоко", 100, "receipt", 1, 100,
            "", "", "", 0)
        val snapshot = Snapshot(
            items = listOf(SyncItem("Хлеб", 1, 1, false, "")),
            archives = listOf(SyncArchive("archive", 100, listOf("Молоко"), listOf(""),
                0, 0, purchaseEvents = listOf(encodePurchaseEvent(event)))),
            customProducts = listOf(CustomProduct(manual, "Один", updatedAt = 1),
                CustomProduct(manual.uppercase(), "Другой", updatedAt = 1)),
            storeProducts = listOf(StoreProduct("store", "unknown:key")),
        )
        val inventory = catalogUuidInventory(snapshot)
        assertTrue("lenta:7" in inventory.missingCards)
        assertTrue("unknown:key" in inventory.invalidKeys)
        assertTrue("item:0:no-product-key" in inventory.unresolvedReferences)
        assertEquals(setOf(customKey(manual), customKey(manual.uppercase())),
            inventory.collisions[UUID.fromString(manual)])
        assertFalse(customKey(manual) in inventory.ids)
        assertFalse(inventory.readyForReferenceMigration)
    }

    @Test fun unknownTombstonesAndAmbiguousStoreRedirectsBlockMigration() {
        val unknown = com.mok.buylist.sync.SyncTomb(com.mok.buylist.sync.TombKind.PRODUCT, "unknown:legacy", 1)
        val first = catalogRedirect("store:source", "store:first", 2)
        val second = catalogRedirect("store:source", "store:second", 3)
        val inventory = catalogUuidInventory(Snapshot(tombs = listOf(unknown, first, second)))
        assertEquals(setOf("tombstone:unknown:legacy:unknown-product-key",
            "redirect:${first.key}", "redirect:${second.key}"), inventory.unresolvedReferences)
        assertFalse(inventory.readyForReferenceMigration)
        assertTrue(catalogUuidInventory(Snapshot(tombs = listOf(first))).readyForReferenceMigration)
    }

    @Test fun malformedLegacyCustomKeysDoNotGetUuidReservations() {
        assertNull(candidateCatalogUuid("custom:two words"))
        assertNull(candidateCatalogUuid("custom:a\tb"))
        assertNull(candidateCatalogUuid("custom: "))
        assertNotNull(candidateCatalogUuid("custom:receipt-product:123:0"))
    }

    @Test fun permanentRedirectDoesNotOverwriteHistoricalId() {
        val source = "custom:a22d1e8a-0acd-4bea-9e44-a30d27e7d0cd"
        val target = "custom:b22d1e8a-0acd-4bea-9e44-a30d27e7d0cd"
        val snapshot = Snapshot(customProducts = listOf(CustomProduct(target.removePrefix("custom:"), "Товар", updatedAt = 1)),
            tombs = listOf(catalogRedirect(source, target, 2)))
        val inventory = catalogUuidInventory(snapshot)
        assertEquals(target, inventory.redirects[source])
        assertNotEquals(inventory.ids[source], inventory.ids[target])
        assertTrue(inventory.readyForReferenceMigration)
    }
}
