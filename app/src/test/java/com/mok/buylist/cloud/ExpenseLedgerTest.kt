package com.mok.buylist.cloud

import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal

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
}
