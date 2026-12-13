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
    private var highestRowsRevision: Long = -1
    private var acknowledged: Snapshot? = null

    /** This cache contains only a snapshot read from or committed to the server.
     * Local pending edits must never stand in for the server payload.
     */
    @Synchronized
    fun rememberRemote(revision: Long, snapshot: Snapshot,
        rows: com.mok.buylist.sync.ListWireManifest? = null): RemoteListSnapshot {
        requireRevision(revision)
        highestRemoteRevision = revision
        if (rows != null) highestRowsRevision = revision
        return RemoteListSnapshot(revision, snapshot, rows).also { remote = it }
    }

    @Synchronized
    fun requireRevision(revision: Long) {
        require(revision >= 0 && revision >= highestRemoteRevision) {
            "Server list revision moved backwards"
        }
    }

    @Synchronized
    fun requireLegacyRevision(revision: Long) {
        requireRevision(revision)
        require(revision > highestRowsRevision) { "Legacy rollback did not advance list revision" }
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

    /** Принимать только реально подтверждённый сервером снимок. */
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

/** Протокол закрепляется за конкретной локальной копией списка. Потеря
 * сетевого кэша или перезапуск не разрешают запись в устаревшем формате.
 * Доступ к состоянию сериализован refreshMutex.
 */
internal class ListProtocolGuard(initiallyActive: Boolean = false) {
    var active: Boolean = initiallyActive
        private set
    private var retryAt: Long = 0L
    private var persistedActive: Boolean = initiallyActive

    fun shouldProbe(now: Long): Boolean = active || now >= retryAt

    fun missing(now: Long, knownRows: Boolean) {
        check(!active && !knownRows) { "V3 list protocol unavailable" }
        retryAt = now + 60_000L
    }

    fun available() {
        retryAt = 0L
    }

    fun confirmedRows(persist: (Boolean) -> Unit) {
        // При ошибке локального хранилища всё равно запрещаем legacy в памяти.
        active = true
        available()
        if (!persistedActive) {
            persist(true)
            persistedActive = true
        }
    }

    fun confirmedLegacy(persist: (Boolean) -> Unit) {
        // Разрешаем старый протокол только после сохранения явного отката.
        if (active || persistedActive) persist(false)
        persistedActive = false
        active = false
        available()
    }

    fun requireLegacy(knownRows: Boolean = false) {
        check(!active && !knownRows) { "V3 list protocol unavailable" }
    }
}
