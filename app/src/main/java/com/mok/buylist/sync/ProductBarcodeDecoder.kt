package com.mok.buylist.sync

import com.mok.buylist.data.retailEanCandidate
import com.mok.buylist.data.validProductBarcode
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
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

    fun decode(luma: ByteArray, rowStride: Int, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0 || rowStride < width ||
            luma.size.toLong() < (height - 1L) * rowStride + width) return null
        fun read(data: ByteArray, stride: Int, w: Int, h: Int): String? = try {
            val source = PlanarYUVLuminanceSource(data, stride, h, 0, 0, w, h, false)
            val result = reader.decodeWithState(BinaryBitmap(HybridBinarizer(source)))
            val code = if (result.barcodeFormat == BarcodeFormat.UPC_E)
                com.google.zxing.oned.UPCEReader.convertUPCEtoUPCA(result.text) else result.text
            code.takeIf { validProductBarcode(it) && it.any { digit -> digit != '0' } &&
                (result.barcodeFormat != BarcodeFormat.ITF || it.length == 14) }
        } catch (_: ReaderException) { null } finally { reader.reset() }

        read(luma, rowStride, width, height)?.let { return it }
        val rotated = ByteArray(width * height)
        for (y in 0 until height) for (x in 0 until width) {
            rotated[x * height + (height - 1 - y)] = luma[y * rowStride + x]
        }
        return read(rotated, height, height, width)
    }
}
