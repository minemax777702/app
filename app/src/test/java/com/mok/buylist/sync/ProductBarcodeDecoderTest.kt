package com.mok.buylist.sync

import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import org.junit.Assert.*
import org.junit.Test

class ProductBarcodeDecoderTest {
    @Test fun readsEanInBothOrientations() {
        val code = "4006381333931"
        val matrix = MultiFormatWriter().encode(code, BarcodeFormat.EAN_13, 320, 160)
        val frame = ByteArray(320 * 160) { index -> if (matrix[index % 320, index / 320]) 0 else 255.toByte() }
        val decoder = ProductBarcodeDecoder()
        assertEquals(code, decoder.decode(frame, 320, 320, 160))
        val rotated = ByteArray(frame.size)
        for (y in 0 until 160) for (x in 0 until 320) rotated[x * 160 + (159 - y)] = frame[y * 320 + x]
        assertEquals(code, decoder.decode(rotated, 160, 160, 320))
    }

    @Test fun matchesOnlyExactOrEquivalentUpc() {
        assertTrue(barcodeMatches("012345678905", "0012345678905"))
        assertFalse(barcodeMatches("12345678", "2345678"))
        assertFalse(barcodeMatches("", ""))
    }

    @Test fun distinguishesPackagingCandidatesFromExactMatches() {
        assertTrue(barcodeMatches("04607958070862", "4607958070862"))
        assertTrue(barcodeMatches("00036000291452", "036000291452"))
        assertFalse(barcodeMatches("14607958070869", "4607958070862"))
        assertTrue(possiblePackagingBarcodeMatch("14607958070869", "4607958070862"))
        assertTrue(possiblePackagingBarcodeMatch("4607958070862", "14607958070869"))
        assertTrue(barcodeSearchMatches("14607958070869", "4607958070862"))
        assertFalse(possiblePackagingBarcodeMatch("14607958070862", "4607958070862"))
    }

    @Test fun readsValidItf14() {
        val code = "14607958070869"
        val matrix = MultiFormatWriter().encode(code, BarcodeFormat.ITF, 440, 160)
        val frame = ByteArray(440 * 160) { index -> if (matrix[index % 440, index / 440]) 0 else 255.toByte() }
        assertEquals(code, ProductBarcodeDecoder().decode(frame, 440, 440, 160))
    }

    @Test fun detectsRestrictedVariableMeasureCodesWithoutTreatingOthersAsWeight() {
        assertTrue(isVariableMeasureBarcode("2101234001000"))
        assertTrue(isVariableMeasureBarcode("2901234001000"))
        assertFalse(isVariableMeasureBarcode("4006381333931"))
        assertFalse(isVariableMeasureBarcode("2101234"))
        assertFalse(isVariableMeasureBarcode("21A1234001000"))
        assertFalse(possibleVariableBarcodeMatch("2101234001000", "2101234002300"))
        assertFalse(possibleVariableBarcodeMatch("2101234001000", "2101235001000"))
        assertFalse(possibleVariableBarcodeMatch("4006381333931", "4006381333932"))
    }

    @Test fun distinguishesBakeryPieceFromChickenWeight() {
        val piece = "2999990426076"
        val chicken = "2421739010340"
        assertTrue(com.mok.buylist.data.validProductBarcode(piece))
        assertTrue(com.mok.buylist.data.validProductBarcode(chicken))
        assertNull(lentaWeightGrams(piece))
        assertEquals(1034, lentaWeightGrams(chicken))
        assertFalse(requiresScannedWeight(null, piece))
        assertFalse(requiresScannedWeight(false, piece))
        assertTrue(requiresScannedWeight(null, chicken))
        assertTrue(requiresScannedWeight(true, chicken))
        assertFalse(requiresScannedWeight(false, chicken))
        assertFalse(possibleVariableBarcodeMatch(piece, "2999990426083"))
        for (code in listOf(piece, chicken)) {
            val matrix = MultiFormatWriter().encode(code, BarcodeFormat.EAN_13, 320, 160)
            val frame = ByteArray(320 * 160) { i -> if (matrix[i % 320, i / 320]) 0 else 255.toByte() }
            assertEquals(code, ProductBarcodeDecoder().decode(frame, 320, 320, 160))
        }
    }

    @Test fun readsRedOnionAndDoesNotConfuseDifferentBakeryProducts() {
        val onion = "2852603003968"
        val lavash = "4670004693827"
        val ciabatta = "2999990388428"
        val puff = "2999990426076"
        assertEquals(396, lentaWeightGrams(onion))
        assertTrue(requiresScannedWeight(null, onion))
        assertNull(lentaWeightGrams(ciabatta))
        assertFalse(requiresScannedWeight(null, ciabatta))
        assertFalse(possibleVariableBarcodeMatch(puff, ciabatta))
        assertFalse(barcodeSearchMatches(puff, ciabatta))
        for (code in listOf(onion, lavash, ciabatta)) {
            val matrix = MultiFormatWriter().encode(code, BarcodeFormat.EAN_13, 320, 160)
            val frame = ByteArray(320 * 160) { i -> if (matrix[i % 320, i / 320]) 0 else 255.toByte() }
            assertEquals(code, ProductBarcodeDecoder().decode(frame, 320, 320, 160))
        }
    }

    @Test fun readsWeightsFromProvidedLentaLabels() {
        assertEquals(338, lentaWeightGrams("2441111003388"))
        assertEquals(806, lentaWeightGrams("2441111008062"))
        assertTrue(possibleVariableBarcodeMatch("2441111003388", "2441111008062"))
        assertNull(lentaWeightGrams("2441111003389"))
        assertNull(lentaWeightGrams("2101234001000"))
    }
}
