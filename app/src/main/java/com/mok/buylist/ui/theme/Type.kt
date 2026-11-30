package com.mok.buylist.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import com.mok.buylist.R

/**
 * Manrope из макетов. Один переменный файл (`res/font/manrope.ttf`, лицензия OFL), насыщенность задаётся осью wght.
 * Нужны только те начертания, что используются в приложении.
 */
val Manrope = FontFamily(
    listOf(
        FontWeight.Normal to 400,
        FontWeight.Medium to 500,
        FontWeight.SemiBold to 600,
        FontWeight.Bold to 700,
        FontWeight.ExtraBold to 800,
    ).map { (weight, axis) ->
        Font(R.font.manrope, weight, variationSettings = FontVariation.Settings(FontVariation.weight(axis)))
    },
)

/** Стандартная типографика Material 3, но шрифтом Manrope: диалоги и шторки берут стили оттуда. */
val ShoppingTypography: Typography = Typography().let { base ->
    base.copy(
        displayLarge = base.displayLarge.copy(fontFamily = Manrope),
        displayMedium = base.displayMedium.copy(fontFamily = Manrope),
        displaySmall = base.displaySmall.copy(fontFamily = Manrope),
        headlineLarge = base.headlineLarge.copy(fontFamily = Manrope),
        headlineMedium = base.headlineMedium.copy(fontFamily = Manrope),
        headlineSmall = base.headlineSmall.copy(fontFamily = Manrope),
        titleLarge = base.titleLarge.copy(fontFamily = Manrope),
        titleMedium = base.titleMedium.copy(fontFamily = Manrope),
        titleSmall = base.titleSmall.copy(fontFamily = Manrope),
        bodyLarge = base.bodyLarge.copy(fontFamily = Manrope),
        bodyMedium = base.bodyMedium.copy(fontFamily = Manrope),
        bodySmall = base.bodySmall.copy(fontFamily = Manrope),
        labelLarge = base.labelLarge.copy(fontFamily = Manrope),
        labelMedium = base.labelMedium.copy(fontFamily = Manrope),
        labelSmall = base.labelSmall.copy(fontFamily = Manrope),
    )
}


/** Shared text roles for the Fresh Cut controls; all sizes scale with system font settings. */
internal object UiTextStyles {
    // Семантические роли заголовков, сохраняющие существующую геометрию.
    val screenTitle = TextStyle(fontFamily = Manrope, fontSize = 27.sp, lineHeight = 33.sp, fontWeight = FontWeight.SemiBold)
    val subScreenTitle = TextStyle(fontFamily = Manrope, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold)
    val screenSubtitle = TextStyle(fontFamily = Manrope, fontSize = 13.sp, lineHeight = 18.sp)
    val receiptTitle = TextStyle(fontFamily = Manrope, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
    val caption = TextStyle(fontFamily = Manrope, fontSize = 12.sp)
    val shoppingTitle = subScreenTitle.copy(lineHeight = 28.sp)
    val shoppingRowTitle = TextStyle(fontFamily = Manrope, fontSize = 15.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold)
    val shoppingRowSubtitle = TextStyle(fontFamily = Manrope, fontSize = 12.sp, lineHeight = 16.sp)
    val bodySmall = TextStyle(fontFamily = Manrope, fontSize = 13.sp)
    val body = TextStyle(fontFamily = Manrope, fontSize = 14.sp)
    val bodyMedium = body.copy(fontWeight = FontWeight.Medium)
    val bodyStrong = body.copy(fontWeight = FontWeight.SemiBold)
    val smallStrong = bodySmall.copy(fontWeight = FontWeight.SemiBold)
    val smallMedium = bodySmall.copy(fontWeight = FontWeight.Medium)
    val captionMedium = caption.copy(fontWeight = FontWeight.Medium)
    val captionStrong = caption.copy(fontWeight = FontWeight.SemiBold)
    val micro = TextStyle(fontFamily = Manrope, fontSize = 11.sp)
    val compactTitle = TextStyle(fontFamily = Manrope, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    val panelTitle = TextStyle(fontFamily = Manrope, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
    val metricValue = TextStyle(fontFamily = Manrope, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
    val metricLabel = caption
    val summaryValue = TextStyle(fontFamily = Manrope, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
    val totalValue = TextStyle(fontFamily = Manrope, fontSize = 32.sp, fontWeight = FontWeight.SemiBold)
    val emptyTitle = TextStyle(fontFamily = Manrope, fontSize = 23.sp, lineHeight = 28.sp,
        letterSpacing = 0.5.sp, fontWeight = FontWeight.SemiBold)
    val emptyDescription = body.copy(lineHeight = 24.sp, letterSpacing = 0.5.sp, fontWeight = FontWeight.Normal)
    val action = TextStyle(fontFamily = Manrope, fontSize = 16.sp, lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp)
    val fieldLabel = TextStyle(fontFamily = Manrope, fontSize = 12.sp, lineHeight = 24.sp,
        fontWeight = FontWeight.Medium, letterSpacing = 0.5.sp)
    val fieldValue = TextStyle(fontFamily = Manrope, fontSize = 15.sp, lineHeight = 24.sp,
        fontWeight = FontWeight.Medium, letterSpacing = 0.5.sp)
    val fieldPlaceholder = fieldValue.copy(fontWeight = FontWeight.Normal)
    // Сохраняет прежнюю метрику BasicTextField поиска.
    val searchInput = TextStyle(fontFamily = Manrope, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    val sectionTitle = TextStyle(fontFamily = Manrope, fontSize = 17.sp, lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp)
    val rowTitle = TextStyle(fontFamily = Manrope, fontSize = 15.sp, lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp)
    val rowSubtitle = TextStyle(fontFamily = Manrope, fontSize = 12.sp, lineHeight = 24.sp,
        fontWeight = FontWeight.Normal, letterSpacing = 0.5.sp)
    val rowValue = TextStyle(fontFamily = Manrope, fontSize = 14.sp, lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp)
}
