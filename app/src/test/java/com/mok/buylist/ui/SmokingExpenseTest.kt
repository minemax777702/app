package com.mok.buylist.ui

import com.mok.buylist.cloud.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class SmokingExpenseTest {
    @Test fun amountUsesExactKopecksAndRejectsInvalidInput() {
        assertEquals(27550L, parseSmokingAmount("275,50"))
        assertEquals(100L, parseSmokingAmount("1"))
        assertEquals(1L, parseSmokingAmount("0.01"))
        assertNull(parseSmokingAmount("0"))
        assertNull(parseSmokingAmount("1.234"))
        assertNull(parseSmokingAmount("-1"))
        assertNull(parseSmokingAmount("1000000.01"))
    }

    @Test fun datesRejectFutureAndInvalidCalendarDays() {
        val today = LocalDate.of(2026,12,3)
        assertEquals(today, parseSmokingDate("03.12.2026", today))
        assertNull(parseSmokingDate("04.12.2026", today))
        assertNull(parseSmokingDate("31.11.2026", today))
    }

    @Test fun disabledHistoryAndAccountIsolation() {
        val access = SmokingAccess("member",false,listOf(SmokingTracking("member",false,true,true)))
        assertFalse(access.canAdd)
        assertTrue(access.showStatistics)
        assertNotNull(access.forPerson(CloudPerson("member","Имя",false,true)))
        assertNull(access.forPerson(CloudPerson("other","Имя",false,true)))
        assertNull(access.forPerson(CloudPerson("member","Имя",true,true)))
    }
}
