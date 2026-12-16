package com.mok.buylist.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.appwidget.updateAll
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mok.buylist.R
import com.mok.buylist.lentaCatalog
import com.mok.buylist.data.PartialAmount
import java.text.NumberFormat
import java.util.Locale
import com.mok.buylist.data.nameKeyOf
import com.mok.buylist.themeSettings
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.ui.theme.UiTextStyles
import com.mok.buylist.ui.theme.Motion
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Основные действия в нижней правой зоне: доступны большим пальцем и не перекрывают список. */
@Composable
internal fun ShoppingQuickActions(
    allPurchased: Boolean,
    finishEnabled: Boolean,
    onFinish: () -> Unit,
    onAdd: () -> Unit,
    onScan: () -> Unit,
) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (allPurchased) {
            Row(
                Modifier.weight(1f).heightIn(min = 52.dp).clip(RoundedCornerShape(UiMetrics.controlRadius))
                    .background(if (finishEnabled) p.card else p.field)
                    .border(1.dp, p.line, RoundedCornerShape(UiMetrics.controlRadius))
                    .clickable(enabled = finishEnabled, role = Role.Button, onClick = onFinish)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(painterResource(R.drawable.ic_check), null, Modifier.size(20.dp),
                    tint = if (finishEnabled) p.text else p.textSecondary)
                Text("Завершить покупки", color = if (finishEnabled) p.text else p.textSecondary,
                    style = UiTextStyles.bodySmall, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold)
            }
        } else Spacer(Modifier.weight(1f))

        Box(
            Modifier.size(54.dp).clip(RoundedCornerShape(UiMetrics.controlRadius))
                .background(p.card).border(1.dp, p.line, RoundedCornerShape(UiMetrics.controlRadius))
                .clickable(role = Role.Button, onClickLabel = "Отметить покупку по штрихкоду", onClick = onScan),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(R.drawable.ic_scan_barcode), "Сканер штрихкодов",
                Modifier.size(26.dp), tint = p.text)
        }
        Row(
            Modifier.height(54.dp).then(if (allPurchased) Modifier.width(54.dp) else Modifier)
                .clip(RoundedCornerShape(UiMetrics.controlRadius)).background(p.actionFill)
                .clickable(role = Role.Button, onClickLabel = "Добавить товар", onClick = onAdd)
                .padding(horizontal = if (allPurchased) 0.dp else 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (allPurchased) Arrangement.Center else Arrangement.spacedBy(8.dp),
        ) {
            Icon(painterResource(R.drawable.ic_plus), if (allPurchased) "Добавить товар" else null,
                Modifier.size(26.dp), tint = p.actionInk)
            if (!allPurchased) Text("Добавить", color = p.actionInk,
                style = UiTextStyles.compactTitle)
        }
    }
}

@Composable
internal fun ShoppingListHeader(
    progress: Progress,
    totals: com.mok.buylist.data.ShoppingTotals,
    themeEnabled: Boolean,
    onToggleTheme: () -> Unit,
    onNotifications: () -> Unit,
    canFinish: Boolean,
    onFinish: () -> Unit,
    onClear: () -> Unit,
    listName: String,
    groupName: String?,
    listPicker: @Composable () -> Unit,
) {
    val p = LocalPalette.current
    var expanded by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    if (confirmClear) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Очистить список?") },
            text = { Text("Непокупленные товары будут удалены, купленные перенесены в архив. Каталог и история сохранятся.") },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { confirmClear = false; onClear() }) { Text("Очистить") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { confirmClear = false }) { Text("Отмена") }
            },
        )
    }
    val fraction by animateFloatAsState(
        if (progress.total > 0) (progress.bought.toFloat() / progress.total).coerceIn(0f, 1f) else 0f,
        animationSpec = Motion.smooth(Motion.Slow), label = "fresh-cut-progress",
    )
    Column(Modifier.fillMaxWidth().statusBarsPadding().animateContentSize(Motion.smooth(Motion.Quick))
        .padding(start = 20.dp, end = 20.dp, top = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (!groupName.isNullOrBlank()) Text(groupName, color = p.textSecondary, style = UiTextStyles.shoppingRowSubtitle,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(listName, color = p.text, style = UiTextStyles.shoppingTitle,
                    maxLines = if (LocalDensity.current.fontScale >= UiMetrics.stackedFontScale) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis)
            }
            listPicker()
            FreshCutToolbarAction(R.drawable.ic_bell, "Уведомления", onNotifications)
            Box {
                FreshCutToolbarAction(R.drawable.ic_more, "Действия со списком", { expanded = true }, enabled = themeEnabled)
                AppDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    AppDropdownMenuItem(text = { Text("Переключить тему") },
                        onClick = { expanded = false; onToggleTheme() })
                    AppDropdownMenuItem(text = { Text("Завершить список") },
                        enabled = canFinish, onClick = { expanded = false; onFinish() })
                    AppDropdownMenuItem(text = { Text("Очистить список") },
                        enabled = progress.total > 0, onClick = { expanded = false; confirmClear = true })
                }
            }
        }
        if (progress.total > 0) {
            Spacer(Modifier.height(8.dp))
            AppCard(inset = UiMetrics.sectionGap) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Куплено ${progress.bought} из ${progress.total}", Modifier.weight(1f),
                        color = p.text, style = UiTextStyles.smallStrong)
                    Text("${if (progress.total > 0) (100f * progress.bought / progress.total).roundToInt().coerceIn(0, 100) else 0}%", color = p.textSecondary, style = UiTextStyles.caption)
                }
                Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(p.field)
                    .drawBehind {
                        val width = size.width * fraction
                        if (width > 0f) drawRoundRect(p.headerFill,
                            size = androidx.compose.ui.geometry.Size(width, size.height),
                            cornerRadius = CornerRadius(2.dp.toPx()))
                    }
                    .semantics { progressBarRangeInfo = ProgressBarRangeInfo(
                        if (progress.total > 0) (progress.bought.toFloat() / progress.total).coerceIn(0f, 1f) else 0f,
                        0f..1f) })
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SummaryAmount(R.drawable.ic_list_check, "Всего", totals.total, p.text)
                    SummaryAmount(R.drawable.ic_tag, "Осталось", totals.remaining, p.text)
                }
            }
        }
    }
}

@Composable
internal fun SummaryAmount(icon: Int, label: String, amount: PartialAmount?, color: Color) {
    if (amount == null || (amount.known == 0 && amount.unknown == 0)) return
    val value = if (amount.known == 0) stringResource(R.string.stats_no_prices_short) else formatAmount(amount)
    val detail = when {
        amount.unknown > 0 -> "$value, позиций без цены: ${amount.unknown}"
        else -> value
    }
    Row(Modifier.semantics { contentDescription = "$label, $detail" }, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(16.dp), tint = color)
        Text("$label · $value", Modifier.clearAndSetSemantics {}, color = color, style = UiTextStyles.captionStrong)
    }
}

internal fun formatAmount(amount: PartialAmount): String {
    val money = NumberFormat.getCurrencyInstance(Locale.forLanguageTag("ru-RU"))
        .format(java.math.BigDecimal.valueOf(amount.kopecks, 2))
    return if (amount.unknown > 0) "≥ $money" else money
}
