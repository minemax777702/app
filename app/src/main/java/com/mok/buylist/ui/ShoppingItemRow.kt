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
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.appwidget.updateAll
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mok.buylist.R
import com.mok.buylist.lentaCatalog
import com.mok.buylist.data.LentaProduct
import com.mok.buylist.data.nameKeyOf
import com.mok.buylist.themeSettings
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.ui.theme.UiTextStyles
import com.mok.buylist.ui.theme.Motion
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
internal fun ShoppingItemRow(
    row: ListRow,
    product: LentaProduct?,
    shopPrices: List<ProductShopPrice>,
    plannedStoreId: String?,
    ownEstimate: Long?,
    address: String,
    onQuantity: (Int) -> Unit,
    canEditWeight: Boolean,
    onWeight: () -> Unit,
    onBuy: () -> Unit,
    onUndo: () -> Unit,
    onRemove: () -> Unit,
    onDetails: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Обёртка свайпа есть всегда (просто выключается), чтобы строка не пересоздавалась и её цвет и значок
    // плавно перетекали из «в списке» в «куплено».
    SwipeToRemove(enabled = row.state == RowState.ACTIVE, onRemove = onRemove, onBuy = onBuy, modifier = modifier) {
        ItemRowContent(row, onBuy, onUndo, product, shopPrices, plannedStoreId, ownEstimate,
            address, onQuantity, canEditWeight, onWeight, onDetails, onRemove)
    }
}

/**
 * Удаление свайпом влево. Чтобы не было случайных срабатываний:
 * - строка идёт за пальцем в обе стороны только при явном горизонтальном движении;
 * - удаление или покупка выполняются, только если строку протянули дальше [SWIPE_REMOVE_FRACTION] ширины и отпустили;
 *   скорость жеста не учитывается, поэтому лёгкий «флик» ничего не удаляет;
 * - красный фон с надписью растёт по мере движения, а на пороге надпись меняется на «Отпустите»
 *   и телефон коротко вибрирует.
 *
 * Строк в списке много, и они создаются прямо во время прокрутки, поэтому в покое обёртка почти ничего не стоит:
 * смещение читается только в слоях измерения и рисования (без перекомпоновки), а красный фон существует,
 * лишь пока строку тянут.
 */
@Composable
private fun SwipeToRemove(
    enabled: Boolean,
    onRemove: () -> Unit,
    onBuy: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val offset = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    var settling by remember { mutableStateOf(false) }
    var settleJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val swiping by remember { derivedStateOf { offset.floatValue != 0f } }
    val buyAction = androidx.compose.runtime.rememberUpdatedState(onBuy)
    val removeAction = androidx.compose.runtime.rememberUpdatedState(onRemove)
    val removeLabel = stringResource(R.string.swipe_delete)

    LaunchedEffect(enabled) {
        if (!enabled) {
            settleJob?.cancel()
            offset.floatValue = 0f
            settling = false
        }
    }

    Box(
        modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RowShape)
            .then(if (enabled) Modifier.semantics {
                customActions = listOf(
                    CustomAccessibilityAction(removeLabel) { if (!settling) { onRemove(); true } else false },
                    CustomAccessibilityAction("Отметить покупку") { if (!settling) { onBuy(); true } else false },
                )
            } else Modifier),
    ) {
        if (enabled && swiping) SwipeBackground(offset, Modifier.matchParentSize())
        Box(
            Modifier.offset { IntOffset(offset.floatValue.roundToInt(), 0) }
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    var accepted = false
                    fun settle(commit: Int) {
                        settling = true
                        settleJob?.cancel()
                        settleJob = scope.launch {
                            try {
                                // Return to the original position even if purchase opens a form
                                // or the operation is rejected. Never leave a row off screen.
                                androidx.compose.animation.core.animate(
                                    initialValue = offset.floatValue,
                                    targetValue = 0f,
                                    animationSpec = Motion.smooth(Motion.Quick),
                                ) { value, _ -> offset.floatValue = value }
                                when (commit) {
                                    -1 -> removeAction.value()
                                    1 -> buyAction.value()
                                }
                            } finally {
                                settling = false
                            }
                        }
                    }
                    detectHorizontalDragGestures(
                        onDragStart = { accepted = !settling },
                        onHorizontalDrag = { change, delta ->
                            if (accepted) {
                                change.consume()
                                offset.floatValue = (offset.floatValue + delta)
                                    .coerceIn(-size.width.toFloat(), size.width.toFloat())
                            }
                        },
                        onDragEnd = {
                            if (accepted) {
                                settle(resolveSwipeCommit(offset.floatValue, size.width))
                            }
                            accepted = false
                        },
                        onDragCancel = {
                            if (accepted) settle(0)
                            accepted = false
                        },
                    )
                },
        ) { content() }
    }
}

/** Красная подложка под сдвигаемой строкой: чем дальше протянули, тем она плотнее; на пороге — «Отпустите». */
@Composable
private fun SwipeBackground(offset: androidx.compose.runtime.FloatState, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    var width by remember { mutableIntStateOf(0) }
    val threshold = width * SWIPE_REMOVE_FRACTION
    val progress = remember(threshold) {
        derivedStateOf { if (threshold > 0f) (kotlin.math.abs(offset.floatValue) / threshold).coerceIn(0f, 1f) else 0f }
    }
    val buying by remember { derivedStateOf { offset.floatValue > 0f } }
    val armed by remember(threshold) { derivedStateOf { progress.value >= 1f } }
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(armed) {
        if (armed) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    }
    Box(
        modifier
            .onSizeChanged { width = it.width }
            .drawBehind {
                drawRoundRect(
                    color = (if (buying) p.actionFill else p.danger).copy(alpha = 0.3f + 0.7f * progress.value),
                    cornerRadius = CornerRadius(UiMetrics.compactCardRadius.toPx()),
                )
            },
    ) {
        Row(
            Modifier
                .matchParentSize()
                .graphicsLayer { alpha = progress.value }
                .padding(horizontal = 22.dp),
            horizontalArrangement = if (buying) Arrangement.Start else Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (buying) {
                Icon(painterResource(R.drawable.ic_check), null, Modifier.size(24.dp), tint = p.actionInk)
                Spacer(Modifier.width(10.dp))
                Text(if (armed) "Отпустите" else "Куплено", color = p.actionInk, style = UiTextStyles.compactTitle)
            } else {
                Text(stringResource(if (armed) R.string.swipe_release else R.string.swipe_delete),
                    color = p.onDanger, style = UiTextStyles.compactTitle)
                Spacer(Modifier.width(10.dp))
                Icon(painterResource(R.drawable.ic_trash), null, Modifier.size(24.dp), tint = p.onDanger)
            }
        }
    }
}

private val RowShape = RoundedCornerShape(UiMetrics.compactCardRadius)

/**
 * Строка товара. Все её переходы («в списке» → «куплено»/«удалено») ведёт одно число [done] от 0 до 1:
 * фон и цвет текста. Раньше на каждую строку приходилось по шесть отдельных
 * анимаций и два контейнера переходов — они создавались при прокрутке и заметно её тормозили. Теперь строка в покое
 * состоит из обычных элементов, а то, что нужно только во время перехода, не создаётся вовсе.
 */
@Composable
private fun ItemRowContent(
    row: ListRow,
    onBuy: () -> Unit,
    onUndo: () -> Unit,
    product: LentaProduct?,
    shopPrices: List<ProductShopPrice>,
    plannedStoreId: String?,
    ownEstimate: Long?,
    address: String,
    onQuantity: (Int) -> Unit,
    canEditWeight: Boolean,
    onWeight: () -> Unit,
    onDetails: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    val state = row.state
    val finished = state != RowState.ACTIVE
    val done by animateFloatAsState(if (finished) 1f else 0f, Motion.smooth(), label = "row-done")
    var actionsExpanded by remember(row.item.id) { mutableStateOf(false) }
    val buyLabel = stringResource(R.string.buy_action)
    val shown = product?.takeIf {
        address.isNotBlank() && it.address == address && it.channel == "locc" &&
            it.priceType == "card" && com.mok.buylist.data.parsePriceKopecks(it.price) != null
    }
    val lowest = displayShopPrice(if (row.item.productId > 0) "lenta:${row.item.productId}" else "custom:${row.item.customProductId}", shopPrices, plannedStoreId)
    val ownPrice = lowest?.priceKopecks ?: ownEstimate.takeIf { lowest == null && plannedStoreId == null }
    val subtitle = when {
        ownPrice != null -> {
            val price = formatUiMoney(ownPrice) + if (product?.isWeighted == true || row.item.weightGrams != null) "/кг" else ""
            if (lowest != null) "${lowest.storeName} · $price" else price
        }
        lowest != null -> "${lowest.storeName} · Без цены"
        shopPrices.isNotEmpty() -> shopPrices.take(2).joinToString(" · ") { it.storeName }
        else -> if (!finished && shown == null) "Без цены" else null
    }
    BoxWithConstraints(
        modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RowShape)
            .background(lerp(p.card, p.boughtBg, done))
            .semantics {
                stateDescription = when (state) {
                    RowState.ACTIVE -> "Не куплено"
                    RowState.BOUGHT -> "Куплено"
                    RowState.REMOVED -> "Удалено"
                }
                customActions = if (finished) listOf(
                    CustomAccessibilityAction("Информация о товаре") { onDetails(); true },
                    CustomAccessibilityAction("Вернуть товар") { onUndo(); true },
                ) else listOf(
                    CustomAccessibilityAction("Информация о товаре") { onDetails(); true },
                ) + (if (canEditWeight) listOf(CustomAccessibilityAction("Изменить вес") { onWeight(); true }) else emptyList()) + listOf(
                    CustomAccessibilityAction("Удалить товар") { onRemove(); true },
                )
            }
            .padding(start = 4.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
    ) {
        val stacked = maxWidth < UiMetrics.shoppingInlineWidth || LocalDensity.current.fontScale >= UiMetrics.stackedFontScale
        val actions: @Composable () -> Unit = {
            ShoppingRowActions(row, finished, actionsExpanded, { actionsExpanded = it },
                onUndo, onQuantity, canEditWeight, onWeight, onDetails, onRemove)
        }
        Row(Modifier.fillMaxWidth().heightIn(min = UiMetrics.touchTarget),
            verticalAlignment = if (stacked) Alignment.Top else Alignment.CenterVertically) {
            Box(
                Modifier.size(UiMetrics.touchTarget)
                    .clickable(enabled = !finished, role = Role.Button, onClickLabel = buyLabel, onClick = onBuy),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(24.dp).clip(RoundedCornerShape(UiMetrics.checkboxRadius))
                        .background(if (finished) p.actionFill else p.card)
                        .border(1.dp, if (finished) p.actionFill else p.ring, RoundedCornerShape(UiMetrics.checkboxRadius)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (state == RowState.BOUGHT) Icon(painterResource(R.drawable.ic_check),
                        contentDescription = null, tint = p.actionInk, modifier = Modifier.size(16.dp))
                    if (state == RowState.REMOVED) Text("−", color = p.actionInk, fontSize = 16.sp)
                }
            }
            Column(Modifier.weight(1f).padding(start = 4.dp, end = 6.dp)) {
                Column(
                    Modifier.fillMaxWidth()
                        .pointerInput(row.item) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        val held = withTimeoutOrNull(3001L) {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Main)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull false
                                if (!change.pressed || change.isConsumed || (change.position - down.position).getDistance() > viewConfiguration.touchSlop)
                                    return@withTimeoutOrNull false
                            }
                            @Suppress("UNREACHABLE_CODE")
                            false
                        } == null
                        if (held) {
                            onDetails()
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                event.changes.forEach { it.consume() }
                            } while (event.changes.any { it.pressed })
                        }
                    }
                }
                        .clickable(role = Role.Button, onClickLabel = "Информация о товаре", onClick = onDetails),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    AppRowText(
                        title = row.item.name, subtitle = subtitle.orEmpty(),
                        titleStyle = UiTextStyles.shoppingRowTitle,
                        subtitleStyle = UiTextStyles.shoppingRowSubtitle,
                        titleColor = if (finished) p.textSecondary else p.text,
                        decoration = if (finished) TextDecoration.LineThrough else null,
                        gap = UiMetrics.textRowGap,
                    )
                }
                if (stacked) {
                    Spacer(Modifier.height(UiMetrics.gap))
                    Box(Modifier.align(Alignment.End)) { actions() }
                }
            }
            if (!stacked) actions()
        }
    }
}

@Composable
private fun ShoppingRowActions(
    row: ListRow,
    finished: Boolean,
    actionsExpanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onUndo: () -> Unit,
    onQuantity: (Int) -> Unit,
    canEditWeight: Boolean,
    onWeight: () -> Unit,
    onDetails: () -> Unit,
    onRemove: () -> Unit,
) {
    val p = LocalPalette.current
    val weight = row.item.weightGrams
    if (finished) {
        androidx.compose.material3.TextButton(onClick = onUndo) {
            Text(stringResource(R.string.undo), color = p.accent, style = UiTextStyles.bodySmall)
        }
    } else {
        AppQuantityControl(
            amount = weight?.let { formatUiWeight(it.toLong()) } ?: row.item.quantity.toString(),
            quantity = row.item.quantity.takeIf { weight == null },
            onQuantity = onQuantity,
            onAmountClick = { onExpandedChange(true) },
        ) {
            AppDropdownMenu(
                expanded = actionsExpanded, onDismissRequest = { onExpandedChange(false) },
            ) {
                if (canEditWeight) AppDropdownMenuItem(text = { Text("Изменить вес") },
                    onClick = { onExpandedChange(false); onWeight() })
                AppDropdownMenuItem(text = { Text("Информация о товаре") },
                    onClick = { onExpandedChange(false); onDetails() })
                AppDropdownMenuItem(text = { Text("Удалить") },
                    onClick = { onExpandedChange(false); onRemove() })
            }
        }
    }
}
