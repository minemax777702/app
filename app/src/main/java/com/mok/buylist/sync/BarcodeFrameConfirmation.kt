package com.mok.buylist.sync

import com.mok.buylist.data.validProductBarcode

/** Only camera recognition is gated; manual input keeps its existing validation. */
internal class BarcodeFrameConfirmation(
    private val requiredFrames: Int = 3,
    private val windowMillis: Long = 1200L,
    private val minIntervalMillis: Long = 60L,
    private val maxGapMillis: Long = 500L,
) {
    private var candidate: String? = null
    private var firstAt = 0L
    private var lastAt = 0L
    private var frames = 0
    private var delivered = false

    fun observe(raw: String?, nowMillis: Long): String? {
        if (delivered) return null
        val code = raw?.takeIf { validProductBarcode(it) && it.any { digit -> digit != '0' } }
        if (code == null) {
            // A blank/unverified frame breaks the sequence, not just a long timeout.
            reset()
            return null
        }
        // Never combine different codes, stale observations or frames from a restarted stream.
        if (code != candidate || nowMillis < lastAt ||
            nowMillis - firstAt > windowMillis || nowMillis - lastAt > maxGapMillis) {
            candidate = code
            firstAt = nowMillis
            lastAt = nowMillis
            frames = 1
        } else if (nowMillis - lastAt >= minIntervalMillis) {
            lastAt = nowMillis
            frames++
        }
        if (frames < requiredFrames) return null
        delivered = true
        return candidate
    }

    private fun reset() {
        candidate = null
        frames = 0
    }
}

/** PreviewView FILL_CENTER uses a 4:3 viewport; scan the same central 90% × 40% band.
 * CameraX rotationDegrees describes clockwise rotation from sensor to display.
 */
internal object ProductBarcodeRegion {
    const val WIDTH_FRACTION = 0.90f
    const val HEIGHT_FRACTION = 0.40f
    const val PREVIEW_ASPECT = 4f / 3f

    data class Luma(val bytes: ByteArray, val width: Int, val height: Int)

    fun extract(source: ByteArray, stride: Int, width: Int, height: Int, rotation: Int): Luma? {
        if (width <= 0 || height <= 0 || stride < width ||
            source.size.toLong() < (height - 1L) * stride + width ||
            rotation !in setOf(0, 90, 180, 270)) return null
        val swapped = rotation == 90 || rotation == 270
        val uprightWidth = if (swapped) height else width
        val uprightHeight = if (swapped) width else height
        val viewportWidth = minOf(uprightWidth, (uprightHeight * PREVIEW_ASPECT).toInt())
        val viewportHeight = minOf(uprightHeight, (uprightWidth / PREVIEW_ASPECT).toInt())
        val w = (viewportWidth * WIDTH_FRACTION).toInt()
        val h = (viewportHeight * HEIGHT_FRACTION).toInt()
        if (w < 32 || h < 16) return null
        val left = (uprightWidth - w) / 2
        val top = (uprightHeight - h) / 2
        val bytes = ByteArray(w * h)
        for (y in 0 until h) {
            val uy = top + y
            for (x in 0 until w) {
                val ux = left + x
                val index = when (rotation) {
                    90 -> (height - 1 - ux) * stride + uy
                    180 -> (height - 1 - uy) * stride + width - 1 - ux
                    270 -> ux * stride + width - 1 - uy
                    else -> uy * stride + ux
                }
                bytes[y * w + x] = source[index]
            }
        }
        return Luma(bytes, w, h)
    }
}
