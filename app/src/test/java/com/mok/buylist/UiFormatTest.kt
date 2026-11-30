package com.mok.buylist

import com.mok.buylist.ui.formatUiCount
import com.mok.buylist.ui.formatUiReceiptDate
import com.mok.buylist.ui.formatUiMoney
import com.mok.buylist.ui.formatUiWeight
import org.junit.Assert.assertEquals
import org.junit.Test

class UiFormatTest {
    @Test fun currencyUsesRussianDecimalAndTwoDigits() {
        assertEquals("129,99 ₽", formatUiMoney(12999))
        assertEquals("89,00 ₽", formatUiMoney(8900))
        assertEquals("0,00 ₽", formatUiMoney(0))
    }

    @Test fun weightUsesRussianDecimalWithoutTrailingZeros() {
        assertEquals("0,75 кг", formatUiWeight(750))
        assertEquals("1 кг", formatUiWeight(1000))
        assertEquals("0,001 кг", formatUiWeight(1))
    }

    @Test fun receiptDateIsReadableAndKeepsLocalTime() {
        assertEquals("29.11.2026, 16:15", formatUiReceiptDate("2026-11-29T16:15:14"))
        assertEquals("29.11.2026, 16:15", formatUiReceiptDate("2026-11-29T16:15:14+03:00"))
        assertEquals("неизвестно", formatUiReceiptDate("неизвестно"))
    }

    @Test fun russianCountHandlesTeensAndLastDigit() {
        fun label(n: Int) = formatUiCount(n, "позиция", "позиции", "позиций")
        assertEquals("1 позиция", label(1))
        assertEquals("2 позиции", label(2))
        assertEquals("11 позиций", label(11))
        assertEquals("14 позиций", label(14))
        assertEquals("21 позиция", label(21))
        assertEquals("0 позиций", label(0))
    }
}
