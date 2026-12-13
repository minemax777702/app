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

    @Test fun typedRemovalMarkersReserveOnlyExplicitProductIds() {
        val tombs = listOf(
            com.mok.buylist.sync.SyncTomb(com.mok.buylist.sync.TombKind.ITEM, "lenta:42", 1),
            com.mok.buylist.sync.SyncTomb(com.mok.buylist.sync.TombKind.HIDDEN, "custom:removed", 2),
            com.mok.buylist.sync.SyncTomb(com.mok.buylist.sync.TombKind.ITEM, "Молоко", 3)
        )
        val inventory = catalogUuidInventory(Snapshot(tombs = tombs))
        assertEquals(setOf("lenta:42", "custom:removed"), inventory.ids.keys)
        assertEquals(setOf("lenta:42", "custom:removed"), inventory.missingCards)
        assertFalse(inventory.readyForReferenceMigration)
        assertEquals(listOf("lenta:-1"), catalogProductReference(-1L, "").keys)
        assertNull(candidateCatalogUuid("lenta:-1"))
    }

    @Test fun ambiguousPurchaseKeepsBothReservationsAndQuarantinesReceiptLink() {
        val source = "custom:a22d1e8a-0acd-4bea-9e44-a30d27e7d0cd"
        val customId = source.removePrefix("custom:")
        val event = PurchaseEvent("event", 7, "Молоко", 100, "receipt", 2, 100,
            "", "", "", 0, customProductId = customId)
        val raw = encodePurchaseEvent(event)
        val snapshot = Snapshot(
            items = listOf(SyncItem("Молоко", 1, 1, false, "", productId = 7, customProductId = customId)),
            archives = listOf(SyncArchive("archive", 100, listOf("Молоко"), listOf(""), 0, 0,
                purchaseEvents = listOf(raw))),
            customProducts = listOf(CustomProduct(customId, "Молоко", updatedAt = 1)),
            receipts = listOf(StoredReceipt("receipt", "archive", "store", "{}", 1)),
            receiptLinks = listOf(StoredReceiptLink("receipt", 0, "event", 1))
        )
        val inventory = catalogUuidInventory(snapshot)
        val mapping = inventory.ids.mapValues { it.value.toString() }
        val item = ShoppingItem(id = "item", name = "Молоко", productId = 7, customProductId = customId)
        val purchase = PurchaseProjection("archive", "bought", 0, "event", null, null,
            "Молоко", "", "store", 2, null, 100, 200, 100, raw)
        val references = materializeCatalogReferences(snapshot, listOf(item), listOf(purchase), emptyList(), inventory, mapping)
        for (type in listOf("item", "purchase", "receipt-link")) {
            val rows = references.filter { it.ownerType == type }
            assertEquals(3, rows.size)
            assertTrue(rows.all { it.status == "multiple-keys" && it.resolvedUuid == null })
            assertEquals(setOf("lenta:7", source), rows.mapNotNull { it.legacyKey }.toSet())
            assertEquals(setOf(mapping.getValue("lenta:7"), mapping.getValue(source)),
                rows.mapNotNull { it.productUuid }.toSet())
        }
        assertEquals(200L, purchase.paidKopecks)
        assertEquals(raw, purchase.rawEvent)
    }

    @Test fun receiptLinkMissingAndDuplicateEventsStayDistinct() {
        val source = "custom:a22d1e8a-0acd-4bea-9e44-a30d27e7d0cd"
        val customId = source.removePrefix("custom:")
        val snapshot = Snapshot(
            customProducts = listOf(CustomProduct(customId, "Хлеб", updatedAt = 1)),
            receipts = listOf(StoredReceipt("receipt", "archive", "store", "{}", 1)),
            receiptLinks = listOf(StoredReceiptLink("receipt", 0, "missing|duplicate|foreign", 1))
        )
        val inventory = catalogUuidInventory(snapshot)
        val verified = inventory.ids.mapValues { it.value.toString() }
        val purchase = PurchaseProjection("archive", "bought", 0, "duplicate", source,
            verified.getValue(source), "Хлеб", "", "store", 1, null, 100, 100, 100, "")
        val rows = materializeCatalogReferences(snapshot, emptyList(),
            listOf(purchase, purchase.copy(lineIndex = 1), purchase.copy(archiveUid = "other", eventId = "foreign")),
            emptyList(), inventory, verified).filter { it.ownerType == "receipt-link" }
        assertEquals(setOf("missing-event", "duplicate-event", "foreign-event"), rows.map { it.status }.toSet())
        assertTrue(rows.all { it.resolvedUuid == null })
    }
}
