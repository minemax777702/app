package com.mok.buylist.cloud

import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

class ExpenseLedgerTest {
    @Test fun anyTwoFieldsDetermineThird() {
        val quantityPrice = ExpenseInputDraft().edit(ExpenseInputField.QUANTITY, "30").edit(ExpenseInputField.PRICE, "65")
        assertEquals("1950,00", quantityPrice.text(ExpenseInputField.AMOUNT))
        val amountPrice = ExpenseInputDraft().edit(ExpenseInputField.AMOUNT, "2000").edit(ExpenseInputField.PRICE, "65")
        assertEquals("30,769", amountPrice.text(ExpenseInputField.QUANTITY))
        val receipt = ExpenseInputDraft().edit(ExpenseInputField.AMOUNT, "1950").edit(ExpenseInputField.QUANTITY, "30")
        assertEquals("65,00", receipt.text(ExpenseInputField.PRICE))
    }

    @Test fun editingCalculatedFieldKeepsMostRecentManualInput() {
        val draft = ExpenseInputDraft().edit(ExpenseInputField.QUANTITY, "30").edit(ExpenseInputField.PRICE, "65")
            .edit(ExpenseInputField.AMOUNT, "2000")
        assertEquals("65", draft.text(ExpenseInputField.PRICE))
        assertEquals("30,769", draft.text(ExpenseInputField.QUANTITY))
        val changed = draft.edit(ExpenseInputField.QUANTITY, "40")
        assertEquals("2000", changed.text(ExpenseInputField.AMOUNT))
        assertEquals("50,00", changed.text(ExpenseInputField.PRICE))
    }

    @Test fun clearingOrInvalidInputDoesNotReuseStaleCalculatedValue() {
        val draft = ExpenseInputDraft.fromReceipt(195000, "30")
        assertEquals(195000L, draft.calculation?.amount)
        val cleared = draft.edit(ExpenseInputField.PRICE, "")
        assertNull(cleared.calculation)
        assertEquals("", cleared.text(ExpenseInputField.AMOUNT))
        assertEquals("30", cleared.text(ExpenseInputField.QUANTITY))
        val invalid = cleared.edit(ExpenseInputField.PRICE, "0")
        assertNull(invalid.calculation)
        assertEquals("", invalid.text(ExpenseInputField.AMOUNT))
        assertEquals("1950,00", invalid.edit(ExpenseInputField.PRICE, "65").text(ExpenseInputField.AMOUNT))
    }

    @Test fun calculateFromVolumeAndPrice() {
        val result = calculateExpense(ExpenseCalculationMode.QUANTITY_PRICE, null, BigDecimal("30"), 6500L)!!
        assertEquals(195000L, result.amount)
        assertEquals(6500L, result.unitPrice)
    }
    @Test fun calculateFromAmountAndPrice() {
        val result = calculateExpense(ExpenseCalculationMode.AMOUNT_PRICE, 200000L, null, 6500L)!!
        assertEquals(BigDecimal("30.769"), result.quantity)
        assertEquals(200000L, result.amount)
        assertEquals(6500L, result.unitPrice)
    }
    @Test fun calculateFromReceipt() {
        assertEquals(6500L, calculateExpense(ExpenseCalculationMode.AMOUNT_QUANTITY, 195000L, BigDecimal("30"), null)!!.unitPrice)
        assertNull(calculateExpense(ExpenseCalculationMode.AMOUNT_PRICE, 200000L, null, 0L))
        assertNull(parseExpenseQuantity("0"))
        assertNull(parseExpenseQuantity("1.2345"))
        assertEquals(BigDecimal("30.125"), parseExpenseQuantity("30,125"))
    }

    @Test fun amountAndCalendarValidationAreSharedByEveryCategory() {
        assertEquals(27550L, parseExpenseMoney("275,50"))
        assertEquals(100L, parseExpenseMoney("1"))
        assertEquals(1L, parseExpenseMoney("0.01"))
        for (invalid in listOf("0", "1.234", "-1", "1000000.01")) assertNull(parseExpenseMoney(invalid))
        val today = LocalDate.of(2026, 12, 3)
        assertEquals(today, parseExpenseDate("03.12.2026", today))
        for (invalid in listOf("04.12.2026", "31.11.2026", "29.02.2026", "31.12.1899"))
            assertNull(parseExpenseDate(invalid, today))
    }

    @Test fun disabledCategoryKeepsHistoryWithoutGivingWriteOrCrossAccountAccess() {
        val category = ExpenseCategory("smoking", "Курение", emptyList(), null, false,
            listOf(ExpensePermission("member", true, true, true)), emptyList())
        val config = ExpenseConfig("member", false, listOf(category))
        assertEquals(listOf(category), config.visibleCategories)
        assertTrue(category.writableUsers("member", false).isEmpty())
        assertNotNull(config.forPerson(CloudPerson("member", "Имя", false, true)))
        assertNull(config.forPerson(CloudPerson("other", "Имя", false, true)))
        assertNull(config.forPerson(CloudPerson("member", "Имя", true, true)))
        assertNull(config.forPerson(CloudPerson("member", "Имя", false, false)))
        val enabled = category.copy(active = true, users = listOf(
            ExpensePermission("member", true, true, true), ExpensePermission("other", true, true, true)))
        assertEquals(listOf("member"), enabled.writableUsers("member", false))
    }

    @Test fun universalLedgerDecodingPreservesHistoricalFacts() {
        val page = decodeLedgerPage("""{"total_kopecks":12999,"count":1,"has_more":false,"entries":[{"id":"id","user_id":"user","expense_date":"2026-12-01","amount_kopecks":12999,"revision":7,"attributes":{}}],"series":[]}""")
        assertEquals(12999L, page.amount)
        assertEquals(1L, page.count)
        assertFalse(page.hasMore)
        assertEquals(LedgerExpense("id", "user", LocalDate.of(2026, 12, 1), 12999, 7, emptyMap()), page.entries.single())
    }
}
