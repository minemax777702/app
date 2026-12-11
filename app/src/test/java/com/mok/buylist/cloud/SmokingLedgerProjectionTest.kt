package com.mok.buylist.cloud

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class SmokingLedgerProjectionTest {
    @Test fun legacyAccessOnlyExposesSmokingAndRespectsCategoryAndAccount() {
        val smoking = ExpenseCategory("smoking", "Курение", emptyList(), null, false,
            listOf(ExpensePermission("a", true, true, true), ExpensePermission("b", true, true, true)), emptyList())
        val fuel = smoking.copy(id = "fuel", active = true)
        val access = ExpenseConfig("a", false, listOf(fuel, smoking)).toSmokingAccess()!!
        assertEquals(listOf("a"), access.users.map { it.userId })
        assertFalse(access.canAdd)
        assertTrue(access.showStatistics)
        assertNull(ExpenseConfig("a", false, listOf(fuel)).toSmokingAccess())
    }

    @Test fun legacyRowsPreserveIdentityDateAmountAndRevision() {
        val row = LedgerExpense("id", "user", LocalDate.of(2026, 12, 1), 12999, 7, emptyMap())
        val page = LedgerPage(12999, 1, listOf(row), false, null, null, emptyList())
        val legacy = page.toSmokingExpensePage()
        assertEquals(page.amount, legacy.totalKopecks)
        assertEquals(page.count, legacy.count)
        assertEquals(page.hasMore, legacy.hasMore)
        assertEquals(row, legacy.entries.single().toLedgerExpense())
    }
}
