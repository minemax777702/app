package com.mok.buylist.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.stateDescription
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mok.buylist.ShoppingApp
import androidx.compose.material3.Icon
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mok.buylist.R
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.ui.theme.UiTextStyles

/** Общие размеры элементов интерфейса, не зависящие от темы. */
internal object UiMetrics {
    val screenInset = 20.dp
    val shoppingInlineWidth = 340.dp
    val catalogInlineWidth = 340.dp
    val compactDetailInlineWidth = 300.dp
    val metricInset = 14.dp
    const val stackedFontScale = 1.3f
    val nestedRadius = 12.dp
    val compactCardRadius = 16.dp
    val cardRadius = 20.dp
    val featureCardRadius = 24.dp
    val heroIconRadius = 20.dp
    val emptyIconRadius = 32.dp
    val segmentedRadius = 14.dp
    val segmentInnerRadius = 11.dp
    val checkboxRadius = 8.dp
    val controlRadius = 16.dp
    val iconRadius = 14.dp
    val sheetRadius = 28.dp
    val touchTarget = 48.dp
    val iconSize = 24.dp
    val textRowGap = 3.dp
    val fieldHeight = 52.dp
    val primaryHeight = 54.dp
    val rowHeight = 68.dp
    val tightGap = 4.dp
    val compactGap = 6.dp
    val gap = 8.dp
    val cardInset = 16.dp
    val statsCardInset = 18.dp
    val searchHeight = 54.dp
    val sectionGap = 12.dp
}

/** App / Empty state (Pixso 27:2137): единая геометрия для обеих тем. */
@Composable
internal fun FreshCutEmptyState(
    icon: Int,
    title: String,
    modifier: Modifier = Modifier,
    description: String? = null,
    fillAvailable: Boolean = true,
    compact: Boolean = false,
) {
    val p = LocalPalette.current
    if (compact) {
        Column(modifier.fillMaxWidth().padding(vertical = UiMetrics.gap),
            verticalArrangement = Arrangement.spacedBy(UiMetrics.tightGap),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(painterResource(icon), null, Modifier.size(24.dp), tint = p.textSecondary)
            Text(title, color = p.textSecondary, style = UiTextStyles.bodySmall,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            if (!description.isNullOrBlank()) Text(description, color = p.textSecondary,
                style = UiTextStyles.caption, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        return
    }
    val bounds = if (fillAvailable) Modifier.fillMaxSize() else Modifier.fillMaxWidth()
    BoxWithConstraints(modifier.then(bounds)) {
        val viewport = if (fillAvailable && constraints.hasBoundedHeight) {
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        } else Modifier.fillMaxWidth()
        Column(
            viewport.padding(
                horizontal = if (fillAvailable) UiMetrics.screenInset else 0.dp,
                vertical = UiMetrics.gap,
            ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
        ) {
            Box(
                Modifier.size(96.dp).clip(RoundedCornerShape(UiMetrics.emptyIconRadius)).background(p.card),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(36.dp), tint = p.text)
            }
            Column(
                Modifier.fillMaxWidth().heightIn(min = 60.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    title,
                    modifier = Modifier.fillMaxWidth(),
                    color = p.text,
                    style = UiTextStyles.emptyTitle,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                if (description != null) {
                    Text(
                        description,
                        modifier = Modifier.fillMaxWidth(),
                        color = p.textSecondary,
                        style = UiTextStyles.emptyDescription,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            }
        }
    }
}

internal enum class FreshCutDestination { LIST, CATALOG, ARCHIVE, STATS, EXPENSES, PROFILE }

@Composable
internal fun FreshCutNavigation(
    current: FreshCutDestination,
    onSelect: (FreshCutDestination) -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    val cloud = (LocalContext.current.applicationContext as ShoppingApp).cloud
    val signedIn by cloud.signedIn.collectAsStateWithLifecycle()
    val status by cloud.status.collectAsStateWithLifecycle()
    val offline = signedIn && status != null
    val destinations = listOf(
        Triple(FreshCutDestination.LIST, R.drawable.ic_shopping_cart, "Список"),
        Triple(FreshCutDestination.CATALOG, R.drawable.ic_package, "Товары"),
        Triple(FreshCutDestination.ARCHIVE, R.drawable.ic_archive, "Архив"),
        Triple(FreshCutDestination.EXPENSES, R.drawable.ic_receipt, "Расходы"),
        Triple(FreshCutDestination.PROFILE, R.drawable.ic_user_round, "Профиль"),
    )
    Row(modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(UiMetrics.cardRadius))
        .background(p.card).border(1.dp, p.line, RoundedCornerShape(UiMetrics.cardRadius)).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        destinations.forEach { (destination, icon, title) ->
            val active = destination == current
            val ink = if (active) p.text else p.textSecondary
            Column(Modifier.weight(1f).heightIn(min = UiMetrics.primaryHeight).clip(RoundedCornerShape(UiMetrics.nestedRadius))
                .clickable(role = Role.Tab) { onSelect(destination) }
                .semantics { selected = active; if (destination == FreshCutDestination.PROFILE && offline) stateDescription = status.orEmpty() },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center) {
                Box(Modifier.size(24.dp, 3.dp).clip(RoundedCornerShape(2.dp))
                    .background(if (active) p.text else p.card))
                Spacer(Modifier.height(4.dp))
                Box(Modifier.size(24.dp)) {
                    Icon(painterResource(icon), null, Modifier.size(24.dp), tint = ink)
                    if (destination == FreshCutDestination.PROFILE && offline) {
                        Box(Modifier.align(Alignment.TopEnd).offset(x = 2.dp, y = (-2).dp)
                            .size(9.dp).clip(CircleShape).background(p.textSecondary).border(1.5.dp, p.card, CircleShape))
                    }
                }
                Text(title, color = ink, fontSize = 11.sp,
                    maxLines = if (LocalDensity.current.fontScale >= 1.3f) Int.MAX_VALUE else 2,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    overflow = TextOverflow.Ellipsis, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium)
            }
        }
    }
}

@Composable
internal fun FreshCutRootHeader(
    eyebrow: String,
    title: String,
    subtitle: String,
    trailing: @Composable () -> Unit = {},
) {
    val p = LocalPalette.current
    val headerMaxLines = if (LocalDensity.current.fontScale >= 1.3f) Int.MAX_VALUE else 2
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = UiMetrics.screenInset, end = UiMetrics.screenInset, top = 6.dp, bottom = 12.dp),
        verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, color = p.text, style = UiTextStyles.screenTitle,
                maxLines = headerMaxLines, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) Text(subtitle, color = p.textSecondary, style = UiTextStyles.screenSubtitle,
                maxLines = headerMaxLines, overflow = TextOverflow.Ellipsis)
        }
        trailing()
    }
}

@Composable
internal fun FreshCutSectionTitle(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier, color = LocalPalette.current.text, style = UiTextStyles.sectionTitle)
}

@Composable
internal fun FreshCutSegments(labels: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        labels.forEachIndexed { index, label ->
            val active = index == selectedIndex
            AppSelectionOption(label, active, { onSelect(index) },
                modifier = Modifier.widthIn(min = 96.dp),
                radius = UiMetrics.controlRadius, activeBackground = p.actionFill, inactiveBackground = p.field,
                activeText = p.actionInk, inactiveText = p.text,
                horizontalPadding = UiMetrics.screenInset, verticalPadding = 0.dp, maxLines = 1)
        }
    }
}

/** Карточка 350 × 68 в макете, адаптивная по ширине и длине текста. */
@Composable
internal fun FreshCutListRow(
    icon: Int, title: String, subtitle: String = "", value: String? = null,
    selected: Boolean = false, onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    showChevron: Boolean = true,
    grouped: Boolean = false,
    actionIcon: Int? = null,
) {
    val p = LocalPalette.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val measurer = androidx.compose.ui.text.rememberTextMeasurer()
        val valueWidth = value?.let {
            with(density) { measurer.measure(it, style = UiTextStyles.rowValue, softWrap = false, maxLines = 1).size.width.toDp() }
        } ?: 0.dp
        val stacked = (value != null || trailing != null) &&
            (maxWidth < UiMetrics.catalogInlineWidth || density.fontScale >= UiMetrics.stackedFontScale || valueWidth > 112.dp)
        val artwork: @Composable () -> Unit = {
            Box(if (grouped) Modifier.size(24.dp) else Modifier.size(UiMetrics.touchTarget).clip(RoundedCornerShape(UiMetrics.iconRadius)).background(p.field),
                contentAlignment = Alignment.Center) {
                if (leading != null) leading() else Icon(painterResource(icon), null, Modifier.size(24.dp), tint = p.text)
            }
        }
        val description: @Composable () -> Unit = {
            AppRowText(title, subtitle)
        }
        val endAction: @Composable () -> Unit = {
            if (trailing != null) trailing()
            else if (selected) Icon(painterResource(R.drawable.ic_check), "Выбрано", Modifier.size(20.dp), tint = p.text)
            else if (actionIcon != null && onClick != null) Icon(painterResource(actionIcon), null, Modifier.size(24.dp), tint = p.textSecondary)
            else if (showChevron && value == null && onClick != null) Icon(painterResource(R.drawable.ic_chevron_down), null,
                Modifier.size(20.dp).rotate(-90f), tint = p.textSecondary)
        }
        Column(Modifier.fillMaxWidth().heightIn(min = if (grouped) 64.dp else UiMetrics.rowHeight)
            .then(if (grouped) Modifier else Modifier.clip(RoundedCornerShape(UiMetrics.cardRadius))
                .background(p.card).border(1.dp, if (selected) p.text else p.line, RoundedCornerShape(UiMetrics.cardRadius)))
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = if (stacked) Alignment.Top else Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                artwork()
                Box(Modifier.weight(1f)) { description() }
                if (!stacked) {
                    if (value != null) Text(value, Modifier.widthIn(max = 112.dp), color = p.text,
                        style = UiTextStyles.rowValue, textAlign = androidx.compose.ui.text.style.TextAlign.End)
                    endAction()
                }
            }
            if (stacked) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                    Box(Modifier.weight(1f)) {
                        if (value != null) Text(value, color = p.text, style = UiTextStyles.rowValue)
                    }
                    endAction()
                }
            }
        }
    }
}

@Composable
internal fun FreshCutSecondaryButton(title: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val p = LocalPalette.current
    Box(modifier.fillMaxWidth().heightIn(min = UiMetrics.fieldHeight).clip(RoundedCornerShape(UiMetrics.controlRadius))
        .background(if (enabled) p.card else p.field).border(1.dp, if (enabled) p.controlOutline else p.line, RoundedCornerShape(UiMetrics.controlRadius))
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
        Text(title, color = if (enabled) p.text else p.textSecondary, style = UiTextStyles.action, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
internal fun FreshCutDetailLine(label: String, value: String, compact: Boolean = false) {
    val p = LocalPalette.current
    if (compact) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = UiMetrics.textRowGap)) {
            if (maxWidth < UiMetrics.compactDetailInlineWidth || LocalDensity.current.fontScale >= UiMetrics.stackedFontScale) {
                Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.tightGap)) {
                    Text(label, color = p.textSecondary, style = UiTextStyles.bodySmall)
                    Text(value, color = p.text, style = UiTextStyles.smallMedium)
                }
            } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                Text(label, Modifier.weight(1f), color = p.textSecondary, style = UiTextStyles.bodySmall)
                Text(value, Modifier.weight(1f), color = p.text, style = UiTextStyles.bodySmall,
                    textAlign = androidx.compose.ui.text.style.TextAlign.End)
            }
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < UiMetrics.catalogInlineWidth || LocalDensity.current.fontScale >= UiMetrics.stackedFontScale) {
            Column(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(label, color = p.textSecondary, style = UiTextStyles.rowSubtitle)
                Text(value, color = p.text, style = UiTextStyles.rowTitle)
            }
        } else {
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(label, Modifier.weight(1f), color = p.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text(value, Modifier.weight(1f), color = p.text, style = UiTextStyles.rowTitle,
                    textAlign = androidx.compose.ui.text.style.TextAlign.End)
            }
        }
    }
}

@Composable
internal fun FreshCutToolbarAction(
    icon: Int, label: String, onClick: () -> Unit,
    primary: Boolean = false, enabled: Boolean = true, quiet: Boolean = false,
    modifier: Modifier = Modifier,
    tint: androidx.compose.ui.graphics.Color? = null,
    iconSize: androidx.compose.ui.unit.Dp = UiMetrics.iconSize,
) {
    val p = LocalPalette.current
    Box(modifier.size(UiMetrics.touchTarget).clip(RoundedCornerShape(UiMetrics.iconRadius))
        .then(if (quiet) Modifier else Modifier.background(if (primary && enabled) p.actionFill else p.field))
        .clickable(enabled = enabled, role = Role.Button, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), label, Modifier.size(iconSize),
            tint = if (!enabled) p.textSecondary else tint ?: if (primary) p.actionInk else p.text)
    }
}

/** Компактная группа строк для больших административных списков. */
@Composable
internal fun <T> FreshCutEntityList(items: List<T>, row: @Composable (T) -> Unit) {
    if (items.isEmpty()) return
    val p = LocalPalette.current
    val shape = RoundedCornerShape(UiMetrics.cardRadius)
    Column(Modifier.fillMaxWidth().clip(shape).background(p.card).border(1.dp, p.line, shape)) {
        items.forEachIndexed { index, item ->
            if (index > 0) HorizontalDivider(Modifier.padding(start = 48.dp, end = 12.dp), color = p.line)
            row(item)
        }
    }
}

/** Единое действие создания сущности после списка. */
@Composable
internal fun FreshCutCreateAction(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        FreshCutToolbarAction(R.drawable.ic_plus, label, onClick, enabled = enabled)
    }
}

/** Вкладки раздела: равномерные либо адаптивные однострочные с прокруткой. */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun FreshCutTabs(labels: List<String>, current: Int, onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier, testTagPrefix: String? = null, scrollable: Boolean = false,
) {
    val p = LocalPalette.current
    if (scrollable) {
        ScrollableFreshCutTabs(labels, current, onSelect, modifier, testTagPrefix)
        return
    }
    val tabSemantics = if (testTagPrefix == null) Modifier else Modifier.semantics { testTagsAsResourceId = true }
    Row(modifier.then(tabSemantics).fillMaxWidth().clip(RoundedCornerShape(UiMetrics.segmentedRadius)).background(p.field).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        labels.forEachIndexed { index, label ->
            val active = index == current
            AppSelectionOption(label, active, { onSelect(index) },
                modifier = Modifier.weight(1f).then(
                    if (testTagPrefix == null) Modifier else Modifier.testTag("$testTagPrefix-$index-${if (active) "selected" else "idle"}")
                ),
                radius = UiMetrics.segmentInnerRadius, activeBackground = p.card, inactiveBackground = p.field,
                activeText = p.text, inactiveText = p.textSecondary,
                horizontalPadding = 2.dp, verticalPadding = UiMetrics.gap, maxLines = 2, emphasizeSelected = true)
        }
    }
}

/** Ширина учитывает реальные метрики шрифта, включая масштабирование.
 * Когда места достаточно, вкладки заполняют строку; иначе прокручиваются.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun ScrollableFreshCutTabs(labels: List<String>, current: Int, onSelect: (Int) -> Unit,
    modifier: Modifier, testTagPrefix: String?,
) {
    if (labels.isEmpty()) return
    val p = LocalPalette.current
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val scroll = rememberScrollState()
    val requesters = remember(labels) { labels.map { BringIntoViewRequester() } }
    val tabSemantics = if (testTagPrefix == null) Modifier else Modifier.semantics { testTagsAsResourceId = true }
    val padding = UiMetrics.sectionGap
    BoxWithConstraints(modifier.then(tabSemantics).fillMaxWidth()
        .clip(RoundedCornerShape(UiMetrics.segmentedRadius)).background(p.field)) {
        val widths = labels.map { label ->
            val normal = measurer.measure(label, style = UiTextStyles.smallMedium, maxLines = 1, softWrap = false, constraints = Constraints()).size.width
            val selected = measurer.measure(label, style = UiTextStyles.smallStrong, maxLines = 1, softWrap = false, constraints = Constraints()).size.width
            maxOf(UiMetrics.touchTarget, with(density) { maxOf(normal, selected).toDp() } + padding * 2 + 1.dp)
        }
        val contentWidth = widths.fold(6.dp) { total, width -> total + width } + 2.dp * (labels.size - 1)
        val extra = (maxWidth - contentWidth).coerceAtLeast(0.dp) / labels.size
        Row(Modifier.fillMaxWidth().horizontalScroll(scroll).padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            labels.forEachIndexed { index, label ->
                val active = index == current
                AppSelectionOption(label, active, { onSelect(index) },
                    modifier = Modifier.width(widths[index] + extra).bringIntoViewRequester(requesters[index]).then(
                        if (testTagPrefix == null) Modifier else Modifier.testTag("$testTagPrefix-$index-${if (active) "selected" else "idle"}")
                    ),
                    radius = UiMetrics.segmentInnerRadius, activeBackground = p.card, inactiveBackground = p.field,
                    activeText = p.text, inactiveText = p.textSecondary, horizontalPadding = padding,
                    verticalPadding = UiMetrics.gap, maxLines = 1, emphasizeSelected = true)
            }
        }
        LaunchedEffect(current, labels) {
            requesters.getOrNull(current)?.bringIntoView()
        }
    }
}

/** Общая кнопка открытия фильтров; параметры определяются конкретным экраном. */
@Composable
internal fun FreshCutFilterAction(onClick: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(onClick = onClick, modifier = modifier.heightIn(min = UiMetrics.touchTarget)) {
        Text("Фильтры", color = LocalPalette.current.text, style = UiTextStyles.action)
    }
}

@Composable
internal fun FreshCutFilterSheet(
    title: String,
    onDismiss: () -> Unit,
    onReset: () -> Unit,
    onApply: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    AppSheet(
        onDismissRequest = onDismiss,
        containerColor = LocalPalette.current.sheet,
        title = { SheetHeader(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.sectionGap)) {
                content()
                TextButton(onClick = onReset, modifier = Modifier.heightIn(min = UiMetrics.touchTarget)) {
                    Text("Сбросить", color = LocalPalette.current.text, style = UiTextStyles.action)
                }
            }
        },
        confirmButton = { SheetActionButton(onClick = onApply) { Text("Применить") } },
    )
}

@Composable
internal fun FreshCutCount(count: Int, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val digits = count.toString().length
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val diameter = (if (digits <= 2) 24.dp else 32.dp) * fontScale
    Box(modifier.size(diameter).clip(CircleShape).background(p.field), contentAlignment = Alignment.Center) {
        Text(count.toString(), color = p.textSecondary, style = UiTextStyles.captionMedium, maxLines = 1)
    }
}

/** One labeled dropdown, shared by filter sheets. */
@Composable
internal fun FilterSelect(label: String, value: String, options: List<String>, onSelect: (Int) -> Unit) {
    val p = LocalPalette.current
    var expanded by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        AppFieldFrame(label,
            rowModifier = Modifier.clickable(enabled = options.size > 1, role = Role.Button,
                onClickLabel = "Выбрать $label") { expanded = true },
            verticalPadding = UiMetrics.sectionGap) {
            Text(value, Modifier.weight(1f), color = p.text, style = UiTextStyles.body)
            if (options.size > 1) Icon(painterResource(R.drawable.ic_chevron_down), null,
                Modifier.size(20.dp).rotate(if (expanded) 180f else 0f), tint = p.textSecondary)
        }
        AppDropdownMenu(expanded, { expanded = false }) {
            options.forEachIndexed { index, title ->
                AppDropdownMenuItem(
                    text = { Text(title, fontWeight = if (title == value) FontWeight.SemiBold else FontWeight.Normal) },
                    onClick = { expanded = false; onSelect(index) },
                    trailingIcon = if (title == value) { { Icon(painterResource(R.drawable.ic_check), "Выбрано", Modifier.size(20.dp)) } } else null,
                )
            }
        }
    }
}


/** Recoverable problem: keep existing content visible and offer one explicit next action. */
@Composable
internal fun FreshCutStatusCard(
    title: String,
    description: String,
    actionLabel: String,
    onAction: () -> Unit,
    warning: Boolean = false,
    enabled: Boolean = true,
) {
    val p = LocalPalette.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(UiMetrics.cardRadius))
            .background(p.card).border(1.dp, p.line, RoundedCornerShape(UiMetrics.cardRadius))
            .padding(UiMetrics.cardInset),
        verticalArrangement = Arrangement.spacedBy(UiMetrics.gap),
    ) {
        Text(title, color = if (warning) p.error else p.text, style = UiTextStyles.sectionTitle,
            modifier = Modifier.semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite })
        Text(description, color = p.textSecondary, style = UiTextStyles.body, lineHeight = 20.sp)
        FreshCutSecondaryButton(actionLabel, onAction, enabled = enabled)
    }
}


/** Первичная загрузка и компактный индикатор фоновой операции используют одни размеры и цвета.
 * Полноэкранное состояние размещается в доступной области; компактное сохраняет видимость результатов.
 */
@Composable
internal fun FreshCutLoading(
    message: String,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val p = LocalPalette.current
    Box(modifier.fillMaxWidth().heightIn(min = 56.dp), contentAlignment = Alignment.Center) {
        if (compact) Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
            AppSpinner(20.dp)
            Text(message, color = p.textSecondary, style = UiTextStyles.bodySmall)
        } else Column(horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(UiMetrics.sectionGap)) {
            AppSpinner(32.dp, strokeWidth = 3.dp)
            Text(message, color = p.textSecondary, style = UiTextStyles.body, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun FreshCutProgress(fraction: Float? = null, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val bar = modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(UiMetrics.gap))
    val progressColor = p.accent
    if (fraction == null) {
        androidx.compose.material3.LinearProgressIndicator(
            modifier = bar,
            color = progressColor,
            trackColor = p.field,
        )
    } else {
        androidx.compose.material3.LinearProgressIndicator(
            progress = { fraction.coerceIn(0f, 1f) },
            modifier = bar,
            color = progressColor,
            trackColor = p.field,
            drawStopIndicator = {},
        )
    }
}

@Composable
internal fun FreshCutSyncStatus(pending: Int, status: String?, syncing: Boolean, onRetry: () -> Unit) {
    val p = LocalPalette.current
    if (pending <= 0 && status == null && !syncing) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = onRetry, enabled = !syncing && status != "Доступ отключён",
            modifier = Modifier.heightIn(min = UiMetrics.touchTarget)) {
            if (syncing) AppSpinner(16.dp)
            else Icon(painterResource(if (status == null) R.drawable.ic_sync else R.drawable.ic_info), null,
                Modifier.size(18.dp), tint = p.textSecondary)
            Spacer(Modifier.width(6.dp))
            Text(if (syncing) "Синхронизация…" else status ?: "Ожидают синхронизации",
                color = p.textSecondary, style = UiTextStyles.caption)
            if (pending > 0) { Spacer(Modifier.width(6.dp)); FreshCutCount(pending) }
        }
    }
}
