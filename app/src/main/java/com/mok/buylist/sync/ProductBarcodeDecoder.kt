package com.mok.buylist.sync

import com.mok.buylist.data.retailEanCandidate
import com.mok.buylist.data.validProductBarcode
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.Result
import com.google.zxing.oned.MultiFormatOneDReader
import com.google.zxing.common.BitArray
import kotlin.math.abs
import com.google.zxing.common.HybridBinarizer

internal fun barcodeMatches(saved: String, scanned: String): Boolean {
    val a = saved.trim()
    val b = scanned.trim()
    if (a.isEmpty() || b.isEmpty()) return false
    if (a == b) return true
    // Zero-padded GTINs are the same identifier, unlike nonzero packaging indicators.
    if (a.length == 14 || b.length == 14) {
        return validProductBarcode(a) && validProductBarcode(b) &&
            a.padStart(14, '0') == b.padStart(14, '0')
    }
    return (a.length == 13 && a.startsWith("0") && a.drop(1) == b) ||
        (b.length == 13 && b.startsWith("0") && b.drop(1) == a)
}

/** Only for user-confirmed search results, never automatic purchase or catalog merging. */
internal fun possiblePackagingBarcodeMatch(saved: String, scanned: String): Boolean {
    val a = saved.trim()
    val b = scanned.trim()
    return retailEanCandidate(a)?.let { barcodeMatches(it, b) } == true ||
        retailEanCandidate(b)?.let { barcodeMatches(it, a) } == true
}

internal fun barcodeSearchMatches(saved: String, query: String): Boolean =
    query.isNotBlank() && ((!validProductBarcode(query) && saved.contains(query)) || barcodeMatches(saved, query) ||
        possiblePackagingBarcodeMatch(saved, query) || possibleVariableBarcodeMatch(saved, query))

/** Внутренний код ограниченного обращения; сам префикс не определяет единицу продажи. */
internal fun isVariableMeasureBarcode(code: String): Boolean =
    code.length == 13 && code.all(Char::isDigit) && code.substring(0, 2).toInt() in 20..29

/** Кандидат на выбор человеком; состав кодов может различаться у магазинов. */
internal fun possibleVariableBarcodeMatch(saved: String, scanned: String): Boolean =
    lentaWeightGrams(saved) != null && lentaWeightGrams(scanned) != null && saved.take(7) == scanned.take(7)

/** Проверенные этикетки Ленты: префиксы 24 и 28 содержат массу в граммах в позициях 8–12. */
internal fun lentaWeightGrams(code: String): Int? =
    code.takeIf { isVariableMeasureBarcode(it) && it.take(2) in setOf("24", "28") && validProductBarcode(it) }
        ?.substring(7, 12)?.toIntOrNull()?.takeIf { it > 0 }

/** Явный тип каталога приоритетнее известного формата весовой этикетки. */
internal fun requiresScannedWeight(isWeighted: Boolean?, code: String): Boolean =
    isWeighted ?: (lentaWeightGrams(code) != null)

/** Читает товарные штрихкоды, включая повёрнутые кадры камеры. */
class ProductBarcodeDecoder {
    private val reader = MultiFormatReader().apply {
        setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(
            BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.UPC_A, BarcodeFormat.UPC_E, BarcodeFormat.ITF),
            DecodeHintType.ALLOWED_LENGTHS to intArrayOf(14),
            DecodeHintType.TRY_HARDER to true))
    }

    private val cameraHints: Map<DecodeHintType, Any> = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.EAN_13, BarcodeFormat.EAN_8,
            BarcodeFormat.UPC_A, BarcodeFormat.UPC_E, BarcodeFormat.ITF),
        DecodeHintType.ALLOWED_LENGTHS to intArrayOf(14),
    )
    private val cameraReader = MultiFormatOneDReader(cameraHints)

    private data class RowMatch(val code: String, val format: BarcodeFormat, val left: Float, val right: Float)

    /**
     * Camera acceptance requires the same real 1D pattern on three separated scanlines.
     * A lone decoded line, random pixels or another code elsewhere in the frame are insufficient.
     */
    fun decodeCamera(luma: ByteArray, width: Int, height: Int): String? {
        if (width < 64 || height < 24 || luma.size.toLong() < width.toLong() * height) return null
        fun read(data: ByteArray, w: Int, h: Int): String? {
            if (w < 64 || h < 24) return null
            val bitmap = BinaryBitmap(HybridBinarizer(PlanarYUVLuminanceSource(data, w, h, 0, 0, w, h, false)))
            val matches = mutableListOf<RowMatch>()
            var row = BitArray(w)
            // Nine distinct lines, spaced across the central 80% of the target.
            for (step in 1..9) {
                val y = h * step / 10
                try {
                    row = bitmap.getBlackRow(y, row)
                } catch (_: ReaderException) { continue }
                var found: RowMatch? = null
                for (reverse in listOf(false, true)) {
                    if (reverse) row.reverse()
                    val result = try { cameraReader.decodeRow(y, row, cameraHints) }
                        catch (_: ReaderException) { null } finally { cameraReader.reset() }
                    if (result != null) {
                        val points = result.resultPoints.orEmpty().map { if (reverse) w - 1f - it.x else it.x }
                        val left = points.minOrNull()
                        val right = points.maxOrNull()
                        val code = normalizedCameraResult(result)
                        if (code != null && left != null && right != null &&
                            right - left >= maxOf(48f, w * 0.12f)) {
                            found = RowMatch(code, result.barcodeFormat, left, right)
                        }
                    }
                    if (reverse) row.reverse()
                    if (found != null) break
                }
                found?.let(matches::add)
            }
            if (matches.map { it.code }.distinct().size != 1) return null
            return matches.firstOrNull { candidate ->
                matches.count { it.code == candidate.code && it.format == candidate.format &&
                    abs(it.left - candidate.left) <= w * 0.12f &&
                    abs(it.right - candidate.right) <= w * 0.12f } >= 3
            }?.code
        }
        read(luma, width, height)?.let { return it }
        // Support a vertical barcode in the target without scanning outside it.
        val rotated = ByteArray(width * height)
        for (y in 0 until height) for (x in 0 until width) {
            rotated[x * height + height - 1 - y] = luma[y * width + x]
        }
        return read(rotated, height, width)
    }

    private fun normalizedCameraResult(result: Result): String? {
        val code = if (result.barcodeFormat == BarcodeFormat.UPC_E)
            com.google.zxing.oned.UPCEReader.convertUPCEtoUPCA(result.text) else result.text
        return code.takeIf { validProductBarcode(it) && it.any { digit -> digit != '0' } &&
            (result.barcodeFormat != BarcodeFormat.ITF || it.length == 14) }
    }

    fun decode(luma: ByteArray, rowStride: Int, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0 || rowStride < width ||
            luma.size.toLong() < (height - 1L) * rowStride + width) return null
        fun read(data: ByteArray, stride: Int, w: Int, h: Int): String? = try {
            val source = PlanarYUVLuminanceSource(data, stride, h, 0, 0, w, h, false)
            val result = reader.decodeWithState(BinaryBitmap(HybridBinarizer(source)))
            normalizedCameraResult(result)
        } catch (_: ReaderException) { null } finally { reader.reset() }

        read(luma, rowStride, width, height)?.let { return it }
        val rotated = ByteArray(width * height)
        for (y in 0 until height) for (x in 0 until width) {
            rotated[x * height + (height - 1 - y)] = luma[y * rowStride + x]
        }
        return read(rotated, height, height, width)
    }
}
