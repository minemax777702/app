package com.mok.buylist.sync

import org.junit.Assert.*
import org.junit.Test

class PlannedStoreSyncTest {
    private val item = SyncItem("Молоко", 10L, 20L, false, "owner", productId = 42)

    @Test fun storeChoiceRoundTripsWithoutChangingExistingWireVersion() {
        val planned = item.copy(plannedStoreId = "shop", plannedStoreAt = 30)
        val snapshot = Snapshot(items = listOf(planned))
        assertEquals(snapshot, SyncCodec.decode(SyncCodec.encode(snapshot)))
        assertEquals(snapshot, BackupCodec.decode(BackupCodec.encode(BackupContents("owner", "Тест", snapshot))).snapshot)
        val old = Snapshot(items = listOf(item))
        assertEquals(old, SyncCodec.decode(SyncCodec.encode(old)))
    }

    @Test fun concurrentQuantityEditAndStoreChoiceConverge() {
        val planned = Snapshot(items = listOf(item.copy(plannedStoreId = "shop", plannedStoreAt = 30)))
        val quantity = Snapshot(items = listOf(item.copy(at = 40, quantity = 2)))
        val merged = SyncMerge.merge(planned, quantity)
        assertEquals(merged, SyncMerge.merge(quantity, planned))
        assertEquals(2, merged.items.single().quantity)
        assertEquals("shop", merged.items.single().plannedStoreId)
        assertEquals(merged, SyncMerge.merge(merged, merged))
        val cleared = Snapshot(items = listOf(item.copy(plannedStoreAt = 50)))
        assertEquals("", SyncMerge.merge(merged, cleared).items.single().plannedStoreId)
    }

    @Test fun plannedPriceSurvivesV3ExchangeInBothDirections() {
        val priced = item.copy(plannedStoreId = "shop", plannedStoreAt = 30,
            plannedPriceKopecks = 8499, plannedPriceStoreId = "shop")
        val local = Snapshot(items = listOf(priced))
        val first = ListWireManifest.fromSnapshot(Snapshot())
        val uploaded = first.withListData(local)
        val remote = first.apply(first.changesTo(uploaded), uploaded.digest).snapshot()
        assertEquals(local, remote)
        val reverse = ListWireManifest.fromSnapshot(remote)
        val edited = Snapshot(items = listOf(priced.copy(at = 40, quantity = 2,
            plannedPriceKopecks = null, plannedPriceStoreId = "")))
        val merged = SyncMerge.merge(reverse.snapshot(), edited)
        assertEquals(8499L, merged.items.single().plannedPriceKopecks)
        assertEquals(2, merged.items.single().quantity)
        assertEquals(merged, SyncMerge.merge(edited, remote))
    }

    @Test fun priceWithoutExplicitStoreChoiceSurvivesV3Rows() {
        val priced = item.copy(plannedPriceKopecks = 6999, plannedPriceStoreId = "shop")
        val snapshot = Snapshot(items = listOf(priced))
        assertEquals(snapshot, ListWireManifest.fromSnapshot(snapshot).snapshot())
    }

    @Test fun recreatedItemDoesNotInheritOldPlan() {
        val planned = Snapshot(items = listOf(item.copy(plannedStoreId = "shop", plannedStoreAt = 30)))
        val recreated = Snapshot(items = listOf(item.copy(createdAt = 40, at = 40)))
        val merged = SyncMerge.merge(planned, recreated)
        assertEquals("", merged.items.single().plannedStoreId)
        assertEquals(0L, merged.items.single().plannedStoreAt)
    }
}
