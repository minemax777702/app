package com.mok.buylist.data

import org.junit.Assert.*
import org.junit.Test

class OutletAcknowledgementTest {
    private val first = OutletPriceObservation("lenta", "50", "lenta:1", 100, 1000, false, "card")
    private val newer = first.copy(observedAt = 200, priceKopecks = 2000)
    private val other = first.copy(outletId = "51")

    @Test fun exactKeyNotLatestTimestampDeterminesAcknowledgement() {
        assertEquals(listOf(newer.copy(synced = true)),
            confirmedOutletPrices(listOf(first, newer, other), listOf(newer)))
        assertEquals(listOf(first.copy(priceKopecks = 900, synced = true)),
            confirmedOutletPrices(listOf(first), listOf(first.copy(priceKopecks = 900), other)))
        assertTrue(confirmedOutletPrices(listOf(first), listOf(other, newer)).isEmpty())
    }

    @Test fun batchesAreFairAndDeduplicatedAcrossReplicas() {
        assertEquals(listOf(first, other, newer),
            outletUploadBatch(listOf(listOf(first, newer), listOf(other, first)), 3))
        assertEquals(listOf(first, other),
            outletUploadBatch(listOf(listOf(first, newer), listOf(other)), 2))
    }

    @Test fun latestCompatibleOfferDoesNotBorrowOtherBranchOrUnit() {
        val wrongUnit = newer.copy(weighted = true, priceKopecks = 100)
        val rows = listOf(first, wrongUnit, other.copy(priceKopecks = 50))
        assertEquals(2, latestOutletObservations(rows, "lenta", "50").size)
        assertEquals(1000L, latestCompatibleOutletQuote(rows, "lenta", "50", false)?.priceKopecks)
        assertEquals(100L, latestCompatibleOutletQuote(rows, "lenta", "50", true)?.priceKopecks)
        assertNull(latestCompatibleOutletQuote(rows, "lenta", "50", null))
        assertNull(latestCompatibleOutletQuote(rows, "lenta", "52", false))
    }

    @Test fun magnitPromotionConditionIsPreservedWithoutInventingRegularPrice() {
        val product = MagnitProduct("123", "Хлеб", 1000, 1500, false, "", null,
            outletId = "992105", observedAt = 100)
        val offer = requireNotNull(magnitOutletObservation(product))
        assertEquals("promotion", offer.priceType)
        assertEquals("Акция", catalogPriceCondition(offer.priceType))
        assertEquals("storefront", magnitOutletObservation(product.copy(oldPriceKopecks = null))?.priceType)
    }

}
