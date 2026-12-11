package com.mok.buylist.data

import org.junit.Assert.*
import org.junit.Test

class SnapshotRowDeltaTest {
    private data class Row(val id: String, val value: Int)

    @Test fun onlyChangedAndRemovedRowsAreMaterialized() {
        val first = Row("a", 1)
        val old = Row("b", 2)
        val updated = old.copy(value = 3)
        val removed = Row("c", 1)
        val added = Row("d", 1)
        val delta = snapshotRowDelta(listOf(first, old, removed), listOf(added, updated, first)) { it.id }
        assertEquals(listOf(removed), delta.removed)
        assertEquals(listOf(added, updated), delta.changed)
        assertEquals(SnapshotRowDelta<Row>(emptyList(), emptyList()),
            snapshotRowDelta(listOf(first, old), listOf(old, first)) { it.id })
    }

    @Test fun duplicateIdentitiesAreRejectedInsteadOfDroppingRows() {
        val row = Row("a", 1)
        assertTrue(runCatching { snapshotRowDelta(listOf(row), listOf(row, row.copy(value = 2))) { it.id } }.isFailure)
    }
}
