package com.mok.buylist.cloud

import com.mok.buylist.sync.Snapshot
import com.mok.buylist.sync.SyncMerge

/**
 * Отличает изменения Room от уведомлений о уже подтверждённых данных.
 * Экземпляр принадлежит одной локальной копии списка; операции атомарны. Периодический опрос остаётся резервом после сбоев сети.
 */
internal class CloudSyncObservation {
    private var acknowledged: Snapshot? = null
    private var observed: Snapshot? = null

    /** Принимать только реально подтверждённый сервером снимок. */
    @Synchronized
    fun acknowledge(snapshot: Snapshot) {
        acknowledged = snapshot
    }

    @Synchronized
    fun shouldSignal(snapshot: Snapshot): Boolean {
        val canonical = SyncMerge.merge(snapshot, snapshot)
        val changed = canonical != observed
        observed = canonical
        return changed && canonical != acknowledged
    }
}
