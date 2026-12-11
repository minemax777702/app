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
}
