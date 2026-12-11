package com.mok.buylist.data

/** Local row materialization of an authoritative, fully merged snapshot.
 * Missing rows may be removed only at this stage, after conflict resolution.
 */
internal data class SnapshotRowDelta<T>(val removed: List<T>, val changed: List<T>)

internal fun <T, K> snapshotRowDelta(before: List<T>, after: List<T>, key: (T) -> K): SnapshotRowDelta<T> {
    val old = before.associateBy(key)
    val next = after.associateBy(key)
    require(old.size == before.size && next.size == after.size) { "Duplicate snapshot row identity" }
    return SnapshotRowDelta(
        removed = before.filter { key(it) !in next },
        changed = after.filter { old[key(it)] != it },
    )
}
