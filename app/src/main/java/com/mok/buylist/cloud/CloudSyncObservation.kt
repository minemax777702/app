package com.mok.buylist.cloud

import com.mok.buylist.sync.Snapshot
import com.mok.buylist.sync.SyncMerge

/**
 * Отличает изменения Room от уведомлений о уже подтверждённых данных.
 * Экземпляр принадлежит одной локальной копии списка; операции атомарны. Периодический опрос остаётся резервом после сбоев сети.
 */
internal data class RemoteListSnapshot(val revision: Long, val snapshot: Snapshot,
    val rows: com.mok.buylist.sync.ListWireManifest? = null)

internal class CloudSyncObservation {
    private var remote: RemoteListSnapshot? = null
    private var highestRemoteRevision: Long = -1
    private var acknowledged: Snapshot? = null

    /** This cache contains only a snapshot read from or committed to the server.
     * Local pending edits must never stand in for the server payload.
     */
    @Synchronized
    fun rememberRemote(revision: Long, snapshot: Snapshot,
        rows: com.mok.buylist.sync.ListWireManifest? = null): RemoteListSnapshot {
        requireRevision(revision)
        highestRemoteRevision = revision
        return RemoteListSnapshot(revision, snapshot, rows).also { remote = it }
    }

    @Synchronized
    fun requireRevision(revision: Long) {
        require(revision >= 0 && revision >= highestRemoteRevision) {
            "Server list revision moved backwards"
        }
    }

    @Synchronized
    fun forgetRemote() { remote = null }

    @Synchronized
    fun knownRemote(): RemoteListSnapshot? = remote

    @Synchronized
    fun unchangedRemote(revision: Long): RemoteListSnapshot =
        checkNotNull(remote?.takeIf { it.revision == revision }) {
            "Server returned an unchanged revision without a matching local base"
        }

    private var observed: Snapshot? = null

    /** Local signal boundary: the captured list rows have been confirmed by the
     * server and catalog rows durably transferred to the account queue.
     * This never changes the independently validated remote manifest. */
    @Synchronized
    fun acknowledge(snapshot: Snapshot) {
        val clean = com.mok.buylist.sync.SharedCatalog.withoutOutletPrices(snapshot)
        acknowledged = SyncMerge.merge(clean, clean)
    }

    @Synchronized
    fun shouldSignal(snapshot: Snapshot): Boolean {
        val clean = com.mok.buylist.sync.SharedCatalog.withoutOutletPrices(snapshot)
        val canonical = SyncMerge.merge(clean, clean)
        val changed = canonical != observed
        observed = canonical
        return changed && canonical != acknowledged
    }
}
