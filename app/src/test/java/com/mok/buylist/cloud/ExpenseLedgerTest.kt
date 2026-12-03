package com.mok.buylist.cloud

import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal

class ExpenseLedgerTest {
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
