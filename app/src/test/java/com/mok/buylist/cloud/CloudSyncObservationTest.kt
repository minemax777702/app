package com.mok.buylist.cloud

import com.mok.buylist.sync.Snapshot
import com.mok.buylist.sync.SyncItem
import com.mok.buylist.sync.SyncMerge
import com.mok.buylist.sync.SyncTomb
import com.mok.buylist.sync.TombKind
import org.junit.Assert.*
import org.junit.Test

class CloudSyncObservationTest {
    private fun item(name: String, at: Long = 1, quantity: Int = 1) =
        SyncItem(name, 1, at, false, "owner", quantity)

    @Test fun unchangedRevisionReusesOnlyTheActualRemoteSnapshot() {
        val state = CloudSyncObservation()
        val remote = Snapshot(items = listOf(item("Milk")))
        val edited = remote.copy(items = listOf(item("Milk", 2, 3)))
        assertNull(state.knownRemote())
        assertTrue(runCatching { state.unchangedRemote(1) }.isFailure)
        state.rememberRemote(1, remote)
        assertTrue(state.shouldSignal(edited))
        assertEquals(remote, state.unchangedRemote(1).snapshot)
        assertTrue(runCatching { state.unchangedRemote(2) }.isFailure)
        state.rememberRemote(2, edited)
        state.acknowledge(edited)
        assertEquals(2L, state.knownRemote()!!.revision)
        assertEquals(edited, state.unchangedRemote(2).snapshot)
        assertFalse(state.shouldSignal(edited))
    }

    @Test fun forgettingBrokenDeltaDoesNotAllowRevisionRegression() {
        val state = CloudSyncObservation()
        val remote = Snapshot(items = listOf(item("Milk")))
        state.rememberRemote(10, remote)
        assertTrue(runCatching { state.rememberRemote(9, Snapshot()) }.isFailure)
        assertEquals(remote, state.knownRemote()?.snapshot)
        state.forgetRemote()
        assertTrue(runCatching { state.rememberRemote(9, Snapshot()) }.isFailure)
        assertNull(state.knownRemote())
        assertEquals(10L, state.rememberRemote(10, remote).revision)
        assertEquals(11L, state.rememberRemote(11, remote).revision)
    }

    @Test fun forgottenRowsRequireFullBaseWithoutRevisionRegression() {
        val state = CloudSyncObservation()
        val snapshot = Snapshot(items = listOf(item("Milk")))
        val rows = com.mok.buylist.sync.ListWireManifest.fromSnapshot(snapshot)
        state.rememberRemote(10, snapshot, rows)
        state.forgetRemote()
        assertTrue(runCatching { state.unchangedRemote(10) }.isFailure)
        assertTrue(runCatching { state.rememberRemote(9, snapshot, rows) }.isFailure)
        assertEquals(rows.digest, state.rememberRemote(10, snapshot, rows).rows?.digest)
    }

    @Test fun ownRoomInvalidationAfterAcknowledgementDoesNotSignal() {
        val state = CloudSyncObservation()
        val snapshot = Snapshot(items = listOf(item("Milk")))
        assertTrue(state.shouldSignal(snapshot))
        state.acknowledge(SyncMerge.merge(snapshot, snapshot))
        assertFalse(state.shouldSignal(snapshot))
        assertFalse(state.shouldSignal(snapshot))
    }

    @Test fun remoteApplicationAndOrderOnlyInvalidationsStayQuiet() {
        val state = CloudSyncObservation()
        val incoming = Snapshot(items = listOf(item("Milk"), item("Bread")))
        state.acknowledge(SyncMerge.merge(incoming, incoming))
        assertFalse(state.shouldSignal(incoming))
        assertFalse(state.shouldSignal(incoming.copy(items = incoming.items.reversed())))
    }

    @Test fun acknowledgementAcceptsNonCanonicalOrderWithoutSpuriousSignal() {
        val state = CloudSyncObservation()
        val snapshot = Snapshot(items = listOf(item("Milk"), item("Bread")))
        state.acknowledge(snapshot)
        assertFalse(state.shouldSignal(snapshot.copy(items = snapshot.items.reversed())))
    }

    @Test fun editsDuringUploadAreNotAcknowledgedByOlderResponse() {
        val state = CloudSyncObservation()
        val sent = Snapshot(items = listOf(item("Milk")))
        val edited = sent.copy(items = listOf(item("Milk", 2, 3)))
        assertTrue(state.shouldSignal(sent))
        state.acknowledge(SyncMerge.merge(sent, sent))
        assertTrue(state.shouldSignal(edited))
        assertFalse(state.shouldSignal(edited)) // резервный опрос всё равно повторяет неудачный обмен
        state.acknowledge(SyncMerge.merge(edited, edited))
        val deleted = Snapshot(tombs = listOf(SyncTomb(TombKind.ITEM, edited.items.single().key, 3)))
        assertTrue(state.shouldSignal(deleted))
    }

    @Test fun returningToAcknowledgedStateDoesNotSuppressLaterChange() {
        val state = CloudSyncObservation()
        val saved = Snapshot(items = listOf(item("Milk")))
        val changed = saved.copy(items = listOf(item("Milk", 2, 2)))
        state.acknowledge(SyncMerge.merge(saved, saved))
        assertTrue(state.shouldSignal(changed))
        assertFalse(state.shouldSignal(saved))
        assertTrue(state.shouldSignal(changed))
    }
    @Test fun accountCatalogCaptureAcknowledgesOnlyTheExportedLocalState() {
        val state = CloudSyncObservation()
        val remote = Snapshot(items = listOf(item("Milk")))
        val base = com.mok.buylist.sync.ListWireManifest.fromSnapshot(remote)
        val local = remote.copy(customProducts = listOf(com.mok.buylist.data.CustomProduct("local", "Молоко", updatedAt = 10)))
        val next = base.withListData(local)
        assertSame(base, next)
        state.rememberRemote(1, next.snapshot(), next)
        state.acknowledge(local)
        assertFalse(state.shouldSignal(local))
        assertEquals(remote, state.knownRemote()!!.snapshot)
        val later = local.copy(customProducts = local.customProducts.map { it.copy(updatedAt = 11, name = "Молоко 1 л") })
        assertTrue(state.shouldSignal(later))
        assertEquals(remote, state.knownRemote()!!.snapshot)
    }

}

class ListProtocolGuardTest {
    @Test fun missingV3BaseCannotBeAcknowledgedAsUnchanged() {
        val state = CloudSyncObservation()
        assertTrue(runCatching { state.unchangedRemote(0) }.isFailure)
    }
}
