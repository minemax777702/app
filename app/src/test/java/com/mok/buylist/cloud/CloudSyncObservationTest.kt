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

    @Test fun rollbackMustAdvancePastTheLastRowsRevisionEvenAfterForgettingBase() {
        val state = CloudSyncObservation()
        val snapshot = Snapshot(items = listOf(item("Milk")))
        val rows = com.mok.buylist.sync.ListWireManifest.fromSnapshot(snapshot)
        state.rememberRemote(10, snapshot, rows)
        state.forgetRemote()
        assertTrue(runCatching { state.requireLegacyRevision(10) }.isFailure)
        assertTrue(runCatching { state.requireLegacyRevision(9) }.isFailure)
        state.requireLegacyRevision(11)
        state.rememberRemote(11, snapshot)
        state.requireLegacyRevision(11)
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
}

class ListProtocolGuardTest {
    @Test fun missingLegacyEndpointIsRetriedAfterOneMinute() {
        val guard = ListProtocolGuard()
        assertTrue(guard.shouldProbe(100))
        guard.missing(100, false)
        assertFalse(guard.shouldProbe(60_099))
        guard.requireLegacy()
        assertTrue(guard.shouldProbe(60_100))
        assertTrue(runCatching { guard.missing(60_100, true) }.isFailure)
    }

    @Test fun persistedRowsProtocolNeverFallsBackAfterRestartOrMissingEndpoint() {
        var persisted = false
        val guard = ListProtocolGuard()
        guard.confirmedRows { persisted = it }
        assertTrue(persisted)
        val reopened = ListProtocolGuard(persisted)
        assertTrue(reopened.shouldProbe(0))
        assertTrue(runCatching { reopened.missing(0, false) }.isFailure)
        assertTrue(runCatching { reopened.requireLegacy() }.isFailure)
        reopened.confirmedLegacy { persisted = it }
        assertFalse(persisted)
        reopened.requireLegacy()
        assertTrue(reopened.shouldProbe(0))
    }

    @Test fun failedPersistenceIsRetriedAndSuccessfulReadsDoNotRewriteDisk() {
        val guard = ListProtocolGuard()
        var attempts = 0
        assertTrue(runCatching {
            guard.confirmedRows { attempts++; error("Disk unavailable") }
        }.isFailure)
        guard.confirmedRows { attempts++; assertTrue(it) }
        guard.confirmedRows { attempts++ }
        assertEquals(2, attempts)
        guard.confirmedLegacy { attempts++; assertFalse(it) }
        guard.confirmedLegacy { attempts++ }
        assertEquals(3, attempts)
        guard.requireLegacy()
    }

    @Test fun failedPersistenceNeverEnablesLegacyWrites() {
        val guard = ListProtocolGuard()
        assertTrue(runCatching { guard.confirmedRows { error("Disk unavailable") } }.isFailure)
        assertTrue(guard.active)
        assertTrue(runCatching { guard.confirmedLegacy { error("Disk unavailable") } }.isFailure)
        assertTrue(guard.active)
        assertTrue(runCatching { guard.requireLegacy() }.isFailure)
    }
}
