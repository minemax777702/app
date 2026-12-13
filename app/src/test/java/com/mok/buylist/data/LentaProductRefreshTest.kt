package com.mok.buylist.data

import org.junit.Assert.*
import org.junit.Test

class LentaProductRefreshTest {
    private val old = LentaProduct(1L, "Старое название", "old.jpg", "400 г",
        "99.90", "card", "4607078115610", "Старый адрес", storeId = 7, channel = "locc", fetchedAt = 10)

    @Test fun detailsWithoutPriceStillUpdateBarcodeAndMetadata() {
        val fresh = old.copy(name = "Новое название", ean = "4607078115627",
            price = "", address = "Новый адрес", storeId = 8, fetchedAt = 20)
        val result = mergeLentaDetails(old, fresh, updatePrice = true)
        assertEquals(fresh.name, result.name)
        assertEquals(fresh.ean, result.ean)
        assertEquals(old.price, result.price)
        assertEquals(old.address, result.address)
        assertEquals(old.storeId, result.storeId)
        assertEquals(old.fetchedAt, result.fetchedAt)
    }

    @Test fun manualPriceDoesNotBlockMetadata() {
        val fresh = old.copy(price = "149.90", ean = "4607078115627", image = "new.jpg")
        val result = mergeLentaDetails(old, fresh, updatePrice = false)
        assertEquals(fresh.ean, result.ean)
        assertEquals(fresh.image, result.image)
        assertEquals(old.price, result.price)
    }

    @Test fun emptyFieldsDoNotEraseExistingData() {
        val fresh = old.copy(name = "", image = "null", pack = "", ean = "null", price = "149.90",
            address = "Новый адрес", storeId = 8, fetchedAt = 20)
        val result = mergeLentaDetails(old, fresh, updatePrice = true)
        assertEquals(old.name, result.name)
        assertEquals(old.image, result.image)
        assertEquals(old.pack, result.pack)
        assertEquals(old.ean, result.ean)
        assertEquals(fresh.price, result.price)
        assertEquals(fresh.address, result.address)
        assertEquals(fresh.fetchedAt, result.fetchedAt)
    }

    @Test fun barcodeNormalization() {
        assertEquals("4607078115627", catalogBarcode(" 4607078115627 "))
        assertEquals("14607958070869", catalogBarcode("14607958070869"))
        assertNull(catalogBarcode("14607958070862"))
        assertNull(catalogBarcode("null"))
        assertNull(catalogBarcode("123"))
        assertNull(catalogBarcode("460707811562x"))
        assertNull(catalogBarcode("2406601000000"))
        assertEquals("2406601005365", catalogBarcode("2406601005365"))
        assertNull(catalogBarcode("0000000000000"))
    }

    @Test fun staleResponseCannotReplaceNewerOfferOrSaleUnit() {
        val recent = old.copy(isWeighted = true, price = "189.99", fetchedAt = 30)
        val stale = recent.copy(isWeighted = false, price = "99.99", fetchedAt = 20)
        assertEquals(recent, mergeLentaDetails(recent, stale, updatePrice = true))
        val newOutlet = recent.copy(address = "Новый адрес", storeId = 8, fetchedAt = 40, price = "")
        val retained = mergeLentaDetails(recent, newOutlet, updatePrice = true)
        assertEquals(recent.address, retained.address)
        assertNull(lentaStoreQuote(retained, newOutlet.address, true))
        assertEquals(18999L, lentaStoreQuote(retained, recent.address, true)?.priceKopecks)
    }
}
