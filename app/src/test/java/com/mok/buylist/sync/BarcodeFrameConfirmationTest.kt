package com.mok.buylist.sync

import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class BarcodeFrameConfirmationTest {
    private val ean = "4006381333931"
    private val other = "4607078115610"

    @Test fun requiresThreeDistinctTimedFrames() {
        val gate = BarcodeFrameConfirmation()
        assertNull(gate.observe(ean, 0))
        assertNull(gate.observe(ean, 20))
        assertNull(gate.observe(ean, 80))
        assertEquals(ean, gate.observe(ean, 160))
        assertNull(gate.observe(ean, 240))
    }

    @Test fun blankAndConflictingFramesResetConfirmation() {
        val gate = BarcodeFrameConfirmation()
        assertNull(gate.observe(ean, 0))
        assertNull(gate.observe(ean, 80))
        assertNull(gate.observe(null, 100))
        assertNull(gate.observe(ean, 160))
        assertNull(gate.observe(other, 240))
        assertNull(gate.observe(other, 320))
        assertEquals(other, gate.observe(other, 400))
    }

    @Test fun invalidZeroAndStaleCodesNeverAccumulate() {
        val gate = BarcodeFrameConfirmation()
        assertNull(gate.observe("0000000000000", 0))
        assertNull(gate.observe("4006381333932", 80))
        assertNull(gate.observe(ean, 160))
        assertNull(gate.observe(ean, 900))
        assertNull(gate.observe(ean, 980))
        assertEquals(ean, gate.observe(ean, 1060))
    }

    private fun image(code: String, format: BarcodeFormat, w: Int, h: Int): ByteArray {
        val matrix = MultiFormatWriter().encode(code, format, w, h)
        return ByteArray(w * h) { i -> if (matrix[i % w, i / w]) 0 else 255.toByte() }
    }

    @Test fun cameraRejectsBlankNoiseAndSingleLine() {
        val decoder = ProductBarcodeDecoder()
        val w = 440
        val h = 160
        assertNull(decoder.decodeCamera(ByteArray(w * h), w, h))
        assertNull(decoder.decodeCamera(ByteArray(w * h) { 255.toByte() }, w, h))
        val random = Random(31)
        repeat(12) {
            assertNull(decoder.decodeCamera(ByteArray(w * h) { random.nextInt(256).toByte() }, w, h))
        }
        val stripe = image(ean, BarcodeFormat.EAN_13, w, h)
        val single = ByteArray(w * h) { 255.toByte() }
        stripe.copyInto(single, w * (h / 2), w * (h / 2), w * (h / 2 + 1))
        assertNull(decoder.decodeCamera(single, w, h))
    }

    @Test fun cameraReadsRealRetailAndPackagingFormats() {
        val decoder = ProductBarcodeDecoder()
        val w = 440
        val h = 160
        for ((code, format) in listOf(ean to BarcodeFormat.EAN_13,
            "96385074" to BarcodeFormat.EAN_8, "036000291452" to BarcodeFormat.UPC_A,
            "14607958070869" to BarcodeFormat.ITF)) {
            val frame = image(code, format, w, h)
            assertTrue(barcodeMatches(code, checkNotNull(decoder.decodeCamera(frame, w, h))))
            val rotated = ByteArray(frame.size)
            for (y in 0 until h) for (x in 0 until w) rotated[x * h + h - 1 - y] = frame[y * w + x]
            assertTrue(barcodeMatches(code, checkNotNull(decoder.decodeCamera(rotated, h, w))))
        }
    }

    @Test fun cameraRegionExcludesCodeOutsideFrameAndRespectsStride() {
        val width = 640
        val height = 480
        val stride = 672
        val frame = ByteArray(stride * height) { 255.toByte() }
        val code = image(ean, BarcodeFormat.EAN_13, 440, 80)
        for (y in 0 until 80) code.copyInto(frame, y * stride + 100, y * 440, (y + 1) * 440)
        val region = checkNotNull(ProductBarcodeRegion.extract(frame, stride, width, height, 0))
        assertNull(ProductBarcodeDecoder().decodeCamera(region.bytes, region.width, region.height))
        for (y in 0 until 80) code.copyInto(frame, (200 + y) * stride + 100, y * 440, (y + 1) * 440)
        val center = checkNotNull(ProductBarcodeRegion.extract(frame, stride, width, height, 0))
        assertEquals(ean, ProductBarcodeDecoder().decodeCamera(center.bytes, center.width, center.height))
    }
}
