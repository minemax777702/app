package com.mok.buylist.cloud

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.math.BigDecimal

class ExpenseOfflineJournalTest {
    private val date = LocalDate.of(2026, 12, 13)
    private val row = LedgerExpense("entry", "owner", date, 195000, 4, mapOf("litres" to "30", "fuel" to "95"))
    private val baseline = ExpenseLocalState(categories = mapOf("fuel" to ExpenseCachedCategory(date, listOf(row))))

    @Test fun lostResponsePreservesOriginalRevisionAndNeverDuplicatesEntry() {
        val mutation = ExpenseMutation("fuel", row.copy(amount = 200000), 4)
        val pending = baseline.enqueue(mutation)
        assertEquals(pending, pending.enqueue(mutation))
        val recovered = decodeExpenseLocalState("owner", encodeExpenseLocalState("owner", pending))
        assertEquals(pending, recovered)
        assertEquals(4L, recovered.mutations.single().args().getValue("expected_revision").jsonPrimitive.long)
        assertEquals(200000L, recovered.projected("fuel")!!.single().amount)
        assertEquals(5L, recovered.projected("fuel")!!.single().revision)
        assertEquals(emptyList<ExpenseMutation>(), recovered.acknowledge(mutation).mutations)
        assertEquals(recovered.projected("fuel"), recovered.acknowledge(mutation).projected("fuel"))
        val newer = row.copy(amount = 220000, revision = 6)
        assertEquals(listOf(newer), mutation.applyTo(listOf(newer)))
    }

    @Test fun blockedAndDeletedMutationsDoNotRewriteServerFacts() {
        val deletion = ExpenseMutation("fuel", row, 4, deleted = true)
        val pending = baseline.enqueue(deletion)
        assertTrue(pending.projected("fuel")!!.isEmpty())
        val blocked = pending.block(deletion, "conflict")
        assertEquals(listOf(row), blocked.projected("fuel"))
        assertEquals(0, blocked.status("owner").pending)
        assertEquals(1, blocked.status("owner").blocked)
        assertEquals(1, decodeExpenseLocalState("owner", encodeExpenseLocalState("owner", blocked)).mutations.size)
        assertEquals(listOf(row.copy(revision = 6)), deletion.applyTo(listOf(row.copy(revision = 6))))
    }

    @Test fun noCrossAccountRowsOrAdministratorConfigLeak() {
        val raw = """[{"id":"fuel","users":[{"user_id":"owner"},{"user_id":"other"}]}]"""
        val clean = privateExpenseConfig(raw, "owner")
        assertEquals(1, clean.single().jsonObject.getValue("users").jsonArray.size)
        val state = baseline.copy(config = clean, admin = true)
        val encoded = encodeExpenseLocalState("owner", state)
        assertFalse(encoded.contains("\"other\""))
        assertTrue(runCatching { decodeExpenseLocalState("other", encoded) }.isFailure)
        assertTrue(runCatching { encodeExpenseLocalState("other", state) }.isFailure)
        assertTrue(runCatching { encodeExpenseLocalState("owner", state.copy(config = Json.parseToJsonElement(raw).jsonArray)) }.isFailure)
    }

    @Test fun localTotalsFiltersAndCursorMatchLedgerContract() {
        val rows = (1..102).map { index ->
            row.copy(id = "%03d".format(index), amount = 6500, attributes = mapOf("litres" to "1", "fuel" to "95"))
        } + row.copy(id = "excluded", attributes = mapOf("litres" to "30", "fuel" to "92"))
        val first = localExpensePage(rows, null, date, mapOf("fuel" to "95"), null, "litres", true)
        assertEquals(102L, first.count)
        assertEquals(663000L, first.amount)
        assertEquals(BigDecimal("102"), first.quantity)
        assertEquals(6500L, first.averagePrice)
        assertEquals(100, first.entries.size)
        assertTrue(first.hasMore && first.offline)
        val next = localExpensePage(rows, null, date, mapOf("fuel" to "95"), first.entries.last(), "litres", true)
        assertEquals(first.amount, next.amount)
        assertEquals(listOf("002", "001"), next.entries.map { it.id })
        assertFalse(next.hasMore)
    }

    @Test fun incompleteCacheNeverInventsTotalAndTransportFailuresAreDistinct() {
        assertNull(ExpenseLocalState().projected("fuel"))
        assertTrue(java.io.IOException().expenseRetryable())
        assertTrue(SessionRpcException(503).expenseRetryable())
        assertFalse(SessionRpcException(403).expenseRetryable())
        assertFalse(SessionRpcException(401).expenseRetryable())
        assertFalse(javax.net.ssl.SSLException("invalid").expenseRetryable())
    }
}
