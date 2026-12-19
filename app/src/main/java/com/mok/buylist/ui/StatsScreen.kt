package com.mok.buylist.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mok.buylist.lentaCatalog
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mok.buylist.R
import com.mok.buylist.data.AppUser
import com.mok.buylist.data.ArchivedList
import com.mok.buylist.data.ShoppingItem
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.ui.theme.UiTextStyles
import com.mok.buylist.ui.theme.Motion
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle

/**
 * Статистика по завершённым спискам из архива. Выезжает поверх архива, как и он поверх главного экрана.
 * Общая по умолчанию; если покупали несколько человек, сверху чипы «Все / имя / имя» — смотреть по каждому отдельно.
 */
@Composable
fun StatsScreen(
    archive: List<ArchivedList>,
    bought: List<ShoppingItem>,
    users: List<AppUser>,
    meId: String,
    onBack: () -> Unit,
    viewModel: ShoppingViewModel,
    navigation: @Composable () -> Unit = {},
    listContext: String = "",
    listPicker: @Composable () -> Unit = {},
) {
    val p = LocalPalette.current
    val familyIndex = rememberShoppingFamilies(viewModel)
    var selectedFamily by rememberSaveable { mutableStateOf<String?>(null) }
    val buyers by catalogComputation(emptyList<AppUser>(), archive, bought, users) {
        val ids = bought.asSequence().filter { it.deleted }.map { it.authorId }.toSet()
        (buyersIn(archive, users) + users.filter { it.id in ids }).distinctBy { it.id }
    }
    val catalog = LocalContext.current.lentaCatalog
    val lentaProducts by catalog.products.collectAsStateWithLifecycle()
    val images = remember(lentaProducts) { lentaProducts.associate { "lenta:${it.id}" to it.image } }
    val barcodeRows by catalog.barcodeRows.collectAsStateWithLifecycle()
    val customProducts by viewModel.customProducts.collectAsStateWithLifecycle()
    val catalogRedirects by viewModel.catalogRedirects.collectAsStateWithLifecycle()
    val stores by viewModel.stores.collectAsStateWithLifecycle()
    val customBarcodes by viewModel.customBarcodes.collectAsStateWithLifecycle()
    val purchaseRows by viewModel.archivedPurchaseProjection.collectAsStateWithLifecycle()
    val historicalCalculation = catalogComputation(emptyList<ExpensePurchase>(), archive, bought, purchaseRows) {
        expensePurchases(archive, bought, purchaseRows)
    }
    val historicalPurchases by historicalCalculation
    val purchasesCalculation = catalogComputation(emptyList<ExpensePurchase>(), historicalPurchases, customProducts, lentaProducts, barcodeRows, customBarcodes, ready = historicalCalculation.isReady) {
        mergeCatalogPriceHistory(historicalPurchases, customProducts, lentaProducts, barcodeRows, customBarcodes)
    }
    val purchases by purchasesCalculation
    var selectedUser by rememberSaveable { mutableStateOf<String?>(null) }
    var period by rememberSaveable { mutableStateOf(ExpensePeriod.MONTH) }
    var section by rememberSaveable { mutableStateOf(0) }
    LaunchedEffect(section) { if (section !in 0..3) section = 0 }
    var filterOpen by rememberSaveable { mutableStateOf(false) }
    val zone = ZoneId.systemDefault()
    val today = remember { java.time.LocalDate.now(zone) }
    // Выбранного человека могло не стать (например, после обмена): тогда снова показываем всех.
    val userId = selectedUser?.takeIf { id -> buyers.any { it.id == id } }
    val requestedPeriod = period
    val statsCalculation = catalogComputation(null as StatsArchiveProjection?, archive, userId, requestedPeriod, today, zone, resetKey = userId) {
        val byUser = if (userId == null) archive else filterByUser(archive, userId)
        val filtered = closedTripsForPeriod(byUser, periodStart(requestedPeriod, today), today, zone)
        StatsArchiveProjection(filtered, computeStats(filtered, System.currentTimeMillis(), zone))
    }
    val shownArchive = statsCalculation.value?.archive.orEmpty()
    val stats = statsCalculation.value?.stats ?: remember(zone) { computeStats(emptyList(), 0L, zone) }
    // Столбики «вырастают» при открытии экрана: один раз, без повторов при прокрутке.
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var selectedProduct by rememberSaveable { mutableStateOf<String?>(null) }
    var monthly by rememberSaveable { mutableStateOf(false) }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }

    val historyCalculation = catalogComputation(emptyList<ExpensePurchase>(), purchases, userId, period, today, zone, resetKey = userId, ready = purchasesCalculation.isReady) {
        val start = periodStart(requestedPeriod, today)
        purchases.filter { row ->
            if (userId != null && row.buyer != userId) return@filter false
            val day = expenseDate(row, zone)
            !day.isAfter(today) && (start == null || !day.isBefore(start))
        }
    }
    val historyPurchases by historyCalculation
    if (selectedProduct != null) {
        ProductDetailsScreen(selectedProduct!!, catalogComputation(emptyList<ExpensePurchase>(), purchases, userId, resetKey = userId, ready = purchasesCalculation.isReady) {
            if (userId == null) purchases else purchases.filter { it.buyer == userId }
        }.value, users, viewModel, onBack = { selectedProduct = null }, navigation = navigation)
        return
    }
    val openedFamily = selectedFamily?.let(familyIndex::family)
    if (openedFamily != null) {
        val activity = androidx.activity.compose.LocalActivity.current as? MainActivity
        FamilyHistoryScreen(openedFamily, catalogComputation(emptyList<ExpensePurchase>(), familyIndex, openedFamily.key, historyPurchases, resetKey = openedFamily.key, ready = historyCalculation.isReady) {
            familyIndex.purchasesForFamily(openedFamily.key, historyPurchases)
        }.value,
            onVariant = { selectedProduct = it }, onBuy = { row ->
                row.custom?.let { product -> viewModel.addCustomProduct(product) { added ->
                    activity?.notifyUser(if (added) "Добавлено в список" else "Уже в списке")
                } } ?: row.lenta?.let { product -> viewModel.addProduct(product) { added ->
                    activity?.notifyUser(if (added) "Добавлено в список" else "Уже в списке")
                } }
            }, onBack = { selectedFamily = null }, navigation = navigation)
        return
    }
    fun openProductOrFamily(key: String) {
        if (familyIndex.family(key) != null) selectedFamily = key else selectedProduct = key
    }
    if (showHistory) {
        BackHandler { showHistory = false }
        ProductHistoryScreen(historyPurchases, onProductClick = ::openProductOrFamily, onBack = { showHistory = false },
            navigation = navigation, images = images, redirects = catalogRedirects, familyIndex = familyIndex)
        return
    }

    Column(Modifier.fillMaxSize().background(p.background)) {
        FreshCutRootHeader("ВАШИ ПОКУПКИ", stringResource(R.string.stats_title), listContext.ifBlank { "Расходы и привычки" }) {
            listPicker()
            FreshCutToolbarAction(R.drawable.ic_history, "История покупок", { showHistory = true })
        }
        if (filterOpen) {
            var draftPeriod by remember { mutableStateOf(period) }
            var draftUser by remember { mutableStateOf(userId) }
            val ids = listOf<String?>(null) + buyers.map { it.id }
            val labels = listOf("Все покупатели") + buyers.map { it.name }
            FreshCutFilterSheet(
                title = "Фильтры статистики",
                onDismiss = { filterOpen = false },
                onReset = { draftPeriod = ExpensePeriod.MONTH; draftUser = null },
                onApply = { period = draftPeriod; selectedUser = draftUser; filterOpen = false },
            ) {
                FilterSelect("Период", draftPeriod.title, ExpensePeriod.entries.map { it.title }) { draftPeriod = ExpensePeriod.entries[it] }
                if (buyers.size > 1) FilterSelect("Покупатель", labels[ids.indexOf(draftUser).coerceAtLeast(0)], labels) { draftUser = ids[it] }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(period.title + " · " + (buyers.firstOrNull { it.id == userId }?.name ?: "Все покупатели"), Modifier.weight(1f), color = p.textSecondary, style = UiTextStyles.bodySmall)
            FreshCutFilterAction(onClick = { filterOpen = true })
        }
        val tabs = listOf("Обзор", "Магазины", "Товары", "Динамика")
        FreshCutTabs(tabs, section.coerceIn(tabs.indices), { section = it; filterOpen = false },
            Modifier.padding(horizontal = UiMetrics.screenInset, vertical = 4.dp), testTagPrefix = "stats-tab", scrollable = true)
        if (!statsCalculation.isReady || !historyCalculation.isReady) {
            FreshCutLoading("Загружаем статистику…", Modifier.weight(1f))
        } else if (shownArchive.isEmpty() && historyPurchases.isEmpty()) {
            val hasHistory = archive.isNotEmpty() || purchases.isNotEmpty()
            EmptyStats(Modifier.weight(1f), hasHistory)
        } else {
            androidx.compose.runtime.key(section, userId) {
            LazyColumn(
                Modifier
                    .weight(1f),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ExpenseStatsPanel(purchases, userId, period, closedTrips = shownArchive, stores = stores,
                        onProductClick = ::openProductOrFamily, section = section, familyIndex = familyIndex) { period = it }
                } }
                if (section == 0 && stats.lists > 0) item { Card {
                    Text(stringResource(R.string.stats_overview), color = p.textSecondary, style = UiTextStyles.bodySmall, fontWeight = FontWeight.Bold)
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NumberCard(stats.items.toString(), stringResource(R.string.stats_items), Modifier.weight(1f))
                        NumberCard(stats.averageItems.toString(), stringResource(R.string.stats_average_label), Modifier.weight(1f))
                    }
                } }
                if (section == 2) item { HistoryButton(onClick = { showHistory = true }) }
                if (section == 3) item { WeeksCard(if (monthly) stats.months else stats.weeks, shown, monthly) { monthly = it } }
                if (section == 0) stats.busiestDay?.let { day ->
                    item {
                    val name = day.getDisplayName(TextStyle.FULL_STANDALONE, java.util.Locale.forLanguageTag("ru-RU"))
                    Card {
                        Text(
                            stringResource(R.string.stats_busiest_day),
                            color = p.textSecondary,
                            style = UiTextStyles.body,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            name.replaceFirstChar { it.uppercase() },
                            color = p.text,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.ExtraBold,
                        )
                    } }
                }
            }
            }
        }
        navigation()
    }
}

private data class StatsArchiveProjection(
    val archive: List<ArchivedList>,
    val stats: ShoppingStats,
)

@Composable
private fun HistoryButton(modifier: Modifier = Modifier, onClick: () -> Unit) {
    val p = LocalPalette.current
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(UiMetrics.cardRadius)).background(p.card)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 18.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(UiMetrics.nestedRadius)).background(p.boughtBg), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_history), contentDescription = null, modifier = Modifier.size(21.dp), tint = p.text)
        }
        Text(stringResource(R.string.stats_product_history), Modifier.weight(1f), color = p.text, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
        Text("›", color = p.textSecondary, fontSize = 24.sp)
    }
}

@Composable
private fun UserChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    Box(
        Modifier
            .height(40.dp)
            .clip(CircleShape)
            .background(if (selected) p.accent else p.chipBg)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (selected) p.onAccent else p.chipText,
            fontSize = 15.sp,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun Card(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    AppCard(modifier = modifier, inset = UiMetrics.statsCardInset, gap = UiMetrics.tightGap) { content() }
}

@Composable
private fun NumberCard(value: String, label: String, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Column(
        modifier,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        AppMetricText(label, value,
            valueStyle = UiTextStyles.metricValue.copy(lineHeight = 30.sp, fontWeight = FontWeight.ExtraBold),
            labelStyle = UiTextStyles.bodySmall.copy(lineHeight = 17.sp, fontWeight = FontWeight.Medium))
    }
}

@Composable
private fun TripCard(averageMinutes: Int, totalMinutes: Int) {
    val p = LocalPalette.current
    Card {
        Text(stringResource(R.string.stats_trip_average), color = p.textSecondary, style = UiTextStyles.bodyMedium)
        Text(durationText(averageMinutes), color = p.accent, fontSize = 30.sp, lineHeight = 34.sp, fontWeight = FontWeight.ExtraBold)
        Text(
            stringResource(R.string.stats_trip_total, durationText(totalMinutes)),
            Modifier.padding(top = 4.dp),
            color = p.textSecondary,
            style = UiTextStyles.body,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun WeeksCard(weeks: List<WeekBar>, shown: Boolean, monthly: Boolean, onMonthlyChange: (Boolean) -> Unit) {
    val p = LocalPalette.current
    val locale = LocalConfiguration.current.locales[0]
    val label = remember(locale, monthly) { DateTimeFormatter.ofPattern(if (monthly) "MM.yy" else "d.MM", locale) }
    val max = weeks.maxOfOrNull { it.lists }?.coerceAtLeast(1) ?: 1
    Card {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.stats_activity), Modifier.weight(1f), color = p.text, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
            PeriodChip(stringResource(R.string.stats_by_week), !monthly) { onMonthlyChange(false) }
            PeriodChip(stringResource(R.string.stats_by_month), monthly) { onMonthlyChange(true) }
        }
        Text(stringResource(if (monthly) R.string.stats_months_subtitle else R.string.stats_weeks_subtitle), color = p.textSecondary, style = UiTextStyles.bodySmall, fontWeight = FontWeight.Medium)
        if (weeks.none { it.lists > 0 }) {
            Text(stringResource(R.string.stats_no_completed_lists), color = p.textSecondary, style = UiTextStyles.bodySmall)
            return@Card
        }
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.fillMaxWidth().height(132.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            weeks.forEachIndexed { index, week ->
                val current = index == weeks.lastIndex
                val fraction = animateFloatAsState(
                    if (shown) week.lists.toFloat() / max else 0f,
                    Motion.smooth(Motion.Slow),
                    label = "week-bar",
                )
                Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
                            if (week.lists > 0) {
                                Text(
                                    week.lists.toString(),
                                    color = p.text,
                                    style = UiTextStyles.caption,
                                    fontWeight = FontWeight.ExtraBold,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(Modifier.height(2.dp))
                            }
                            Box(
                                Modifier
                                    .fillMaxWidth(0.65f)
                                    .height(maxOf(4.dp, 80.dp * fraction.value))
                                    .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp, bottomStart = 3.dp, bottomEnd = 3.dp))
                                    .background(if (week.lists == 0) p.boughtBg else if (current) p.accent else p.ring),
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        label.format(week.start),
                        color = if (current) p.text else p.textSecondary,
                        fontSize = 11.sp,
                        fontWeight = if (current) FontWeight.ExtraBold else FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun PeriodChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    Box(Modifier.height(48.dp).clip(CircleShape).background(if (selected) p.accent else p.chipBg)
        .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
        Text(text, color = if (selected) p.onAccent else p.chipText, style = UiTextStyles.caption, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun EmptyStats(modifier: Modifier = Modifier, filtered: Boolean = false) {
    FreshCutEmptyState(
        icon = R.drawable.ic_chart,
        title = stringResource(R.string.empty_statistics_title),
        description = stringResource(if (filtered) R.string.empty_period_description else R.string.empty_statistics_description),
        modifier = modifier,
    )
}

