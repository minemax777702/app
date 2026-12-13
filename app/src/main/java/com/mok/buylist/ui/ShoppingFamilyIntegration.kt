package com.mok.buylist.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mok.buylist.R
import com.mok.buylist.ShoppingApp
import com.mok.buylist.data.*
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.ui.theme.UiTextStyles

internal data class ShoppingFamily(val key: String, val title: String, val members: Set<String>, val rows: List<ProductSearchRow>,
    val prices: Map<String, List<ProductShopPrice>> = emptyMap(),
    val coverKey: String? = null,
    val variantTitles: Map<String, String> = emptyMap()) {
    val representative get() = rows.firstOrNull { it.key == coverKey } ?: cheapestFamilyVariant(rows)
}

internal class ShoppingFamilyIndex(
    groups: Map<String, Set<String>>,
    titles: Map<String, String>,
    rows: List<ProductSearchRow>,
    private val identities: Map<String, String> = emptyMap(),
    prices: Map<String, List<ProductShopPrice>> = emptyMap(),
    covers: Map<String, String> = emptyMap(),
    variantTitles: Map<String, String> = emptyMap(),
) {
    private val byKey = rows.associateBy { it.key }
    val families = groups.toSortedMap().map { (key, members) ->
        val variants = members.mapNotNull(byKey::get)
        ShoppingFamily(key, titles[key] ?: productFamilyDisplayName(variants.map(::familyRowName)), members, variants,
            prices.filterKeys { it in members }, covers[key], variantTitles.filterKeys { it in members })
    }
    private val byFamily = families.associateBy { it.key }
    private val membership = families.flatMap { family -> family.members.map { (identities[it] ?: it) to family.key } }
        .groupBy({ it.first }, { it.second }).mapNotNull { (key, values) ->
            values.distinct().singleOrNull()?.let { key to it }
        }.toMap()
    fun family(key: String) = byFamily[key]
    fun familyForProduct(key: String) = membership[identities[key] ?: key]?.let(byFamily::get)
    fun alternatives(key: String): ShoppingFamily? {
        val family = familyForProduct(key) ?: return null
        val canonical = identities[key] ?: key
        return family.copy(rows = family.rows.filter { (identities[it.key] ?: it.key) != canonical })
            .takeIf { it.rows.isNotEmpty() }
    }
    fun matches(query: String): List<ShoppingFamily> {
        if (query.isBlank() || isBarcodeSearch(query)) return emptyList()
        return families.filter { family ->
            family.rows.size >= 2 && (matchesProductSearch(family.title, "", query) ||
                family.rows.any { row -> matchesProductSearch(familyRowName(row), row.lenta?.pack.orEmpty(), query) ||
                    family.variantTitles[row.key]?.let { matchesProductSearch(it, "", query) } == true })
        }.sortedBy { it.title.lowercase() }
    }
    // Read-only statistics projection. Purchase IDs, weights and money remain unchanged.
    fun groupedPurchases(rows: List<ExpensePurchase>): List<ExpensePurchase> = rows.map { row ->
        val family = familyForProduct(row.productKey)
        if (family == null) row else row.copy(productKey = family.key, name = family.title)
    }
    fun purchasesForFamily(key: String, purchases: List<ExpensePurchase>): List<ExpensePurchase> =
        purchases.filter { familyForProduct(it.productKey)?.key == key }
}

internal fun familyRowName(row: ProductSearchRow): String =
    row.custom?.name ?: row.lenta?.name ?: row.magnit?.name.orEmpty()

internal fun familyRowsForStore(family: ShoppingFamily, storeId: String?): List<ProductSearchRow> {
    if (storeId == null) return family.rows
    return family.rows.mapNotNull { row ->
        val price = family.prices[row.key]?.firstOrNull { it.storeId == storeId } ?: return@mapNotNull null
        row.custom?.let { ProductSearchRow.custom(it, price.priceKopecks) }
            ?: row.lenta?.let { ProductSearchRow.lenta(it, price.priceKopecks) }
    }
}

internal fun familyPriceOrder(rows: List<ProductSearchRow>, sort: ProductSort): List<ProductSearchRow> =
    if (sort == ProductSort.UNIT_ASC || sort == ProductSort.UNIT_DESC) {
        // Kilograms and liters are separate comparison domains.
        rows.groupBy { it.normalized?.unit }.entries.sortedBy { it.key?.ordinal ?: Int.MAX_VALUE }
            .flatMap { (_, variants) -> sortProductRows(variants, sort) }
    } else sortProductRows(rows, sort)

@Composable
internal fun rememberShoppingFamilies(viewModel: ShoppingViewModel): ShoppingFamilyIndex {
    val context = LocalContext.current
    val cloud = (context.applicationContext as ShoppingApp).cloud
    val signedIn by cloud.signedIn.collectAsStateWithLifecycle()
    val directory by cloud.directory.collectAsStateWithLifecycle()
    val account by cloud.catalogFamilies.collectAsStateWithLifecycle()
    val uid = directory.me?.id
    LaunchedEffect(uid, signedIn) {
        if (signedIn && uid != null) { cloud.restoreCatalogFamilies(uid); cloud.signal() }
    }
    val localGroups = remember(context, signedIn) { ProductFamilyPreferences(context).read() }
    val state = account?.takeIf { signedIn && it.account == uid }?.visible
    val groups = if (signedIn) state?.groups.orEmpty() else localGroups
    val titles = state?.titles.orEmpty()
    val covers = state?.covers.orEmpty()
    val variantTitles = state?.variantTitles.orEmpty()
    val custom by viewModel.customProducts.collectAsStateWithLifecycle()
    val lenta by viewModel.lenta.products.collectAsStateWithLifecycle()
    val address by viewModel.lenta.address.collectAsStateWithLifecycle()
    val customCodes by viewModel.customBarcodes.collectAsStateWithLifecycle()
    val lentaCodes by viewModel.lenta.barcodeRows.collectAsStateWithLifecycle()
    val links by viewModel.storeProducts.collectAsStateWithLifecycle()
    val stores by viewModel.stores.collectAsStateWithLifecycle()
    val archive by viewModel.archive.collectAsStateWithLifecycle()
    val bought by viewModel.bought.collectAsStateWithLifecycle()
    val redirects by viewModel.catalogRedirects.collectAsStateWithLifecycle()
    val magnitOffers by viewModel.magnitOffers.collectAsStateWithLifecycle()
    val identities by viewModel.catalogIdentities.collectAsStateWithLifecycle()
    val result by catalogComputation(ShoppingFamilyIndex(emptyMap(), emptyMap(), emptyList()), groups, titles, covers, variantTitles, custom, lenta, address, links, stores, archive, bought, identities, magnitOffers, resetKey = uid to signedIn) {
        val prices = ProductShopPriceIndex(stores, links, expensePurchases(archive, bought), identities, lenta, address, magnitOffers)
        val memberKeys = groups.values.flatten().toSet()
        val offers = memberKeys.associateWith { prices.prices(it) }
        val rows = custom.filter { !it.deleted && "custom:" + it.id in memberKeys }.map {
            ProductSearchRow.custom(it, cheapestShopPrice(offers["custom:" + it.id].orEmpty())?.priceKopecks ?: it.estimatedPriceKopecks)
        } + lenta.filter { "lenta:" + it.id in memberKeys }.map {
            ProductSearchRow.lenta(it, cheapestShopPrice(offers["lenta:" + it.id].orEmpty())?.priceKopecks ?: searchCatalogPrice(it, address))
        }
        ShoppingFamilyIndex(groups, titles, rows, identities, offers, covers, variantTitles)
    }
    return result
}

@Composable
internal fun FamilySearchResults(index: ShoppingFamilyIndex, query: String, onSelect: (ShoppingFamily) -> Unit) {
    val matches = remember(index, query) { index.matches(query) }
    if (matches.isNotEmpty()) {
        FreshCutSectionTitle("Семейства товаров")
        if (matches.size == 1) {
            val family = matches.single()
            FreshCutListRow(R.drawable.ic_package, family.title, "Вариантов: " + family.rows.size,
                onClick = { onSelect(family) }, leading = {
                    family.representative?.let { row -> CatalogIdentityArtwork(row.key, familyRowName(row), row.lenta?.image.orEmpty(),
                        row.custom?.id?.let(::magnitExternalId), Modifier.size(UiMetrics.touchTarget)) }
                })
        } else {
            FilterSelect("Найдено семейств: " + matches.size, "Выберите семейство",
                matches.map { it.title + " · " + it.rows.size }) { index ->
                matches.getOrNull(index)?.let(onSelect)
            }
        }
    }
}

@Composable
internal fun FamilyVariantList(family: ShoppingFamily, modifier: Modifier = Modifier,
    onSelect: (ProductSearchRow) -> Unit) {
    var sort by rememberSaveable(family.key) { mutableStateOf(ProductSort.UNIT_ASC) }
    var selectedStore by rememberSaveable(family.key) { mutableStateOf<String?>(null) }
    val stores = remember(family) { family.rows.flatMap { family.prices[it.key].orEmpty() }.distinctBy { it.storeId }.sortedBy { it.storeName } }
    val storeId = selectedStore?.takeIf { id -> stores.any { it.storeId == id } }
    val rows = remember(family, sort, storeId) { familyPriceOrder(familyRowsForStore(family, storeId), sort) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
        if (stores.size > 1) FilterSelect("Магазин", stores.firstOrNull { it.storeId == storeId }?.storeName ?: "Все магазины",
            listOf("Все магазины") + stores.map { it.storeName }) { selectedStore = stores.getOrNull(it - 1)?.storeId }
        FilterSelect("Сортировка", sort.label, listOf(ProductSort.UNIT_ASC, ProductSort.PRICE_ASC, ProductSort.PRICE_DESC, ProductSort.DEFAULT).map { it.label }) {
            sort = listOf(ProductSort.UNIT_ASC, ProductSort.PRICE_ASC, ProductSort.PRICE_DESC, ProductSort.DEFAULT)[it]
        }
        Text("Известные цены. Выберите конкретный вариант.", color = LocalPalette.current.textSecondary, style = UiTextStyles.bodySmall)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
            items(rows, key = { it.key }) { row ->
                val weighted = row.custom?.isWeighted == true || row.lenta?.isWeighted == true
                val offers = family.prices[row.key].orEmpty()
                val offer = if (storeId == null) cheapestShopPrice(offers) else offers.firstOrNull { it.storeId == storeId }
                val label = offer?.let { it.storeName + " · " + it.source.label } ?: if (row.price != null) "Ориентировочная цена" else "Цена не указана"
                val shortTitle = family.variantTitles[row.key]
                CatalogResultCard(shortTitle ?: familyRowName(row), if (shortTitle == null) label else familyRowName(row) + " · " + label, row, weighted, image = {
                    CatalogIdentityArtwork(row.key, familyRowName(row), row.lenta?.image.orEmpty(),
                        row.custom?.id?.let(::magnitExternalId), Modifier.size(UiMetrics.touchTarget))
                }, onClick = { onSelect(row) })
            }
        }
    }
}

@Composable
internal fun FamilyHistoryScreen(family: ShoppingFamily, purchases: List<ExpensePurchase>,
    onVariant: (String) -> Unit, onBuy: (ProductSearchRow) -> Unit, onBack: () -> Unit,
    navigation: @Composable () -> Unit = {}) {
    val p = LocalPalette.current
    val actual = remember(purchases) { purchases.groupBy { it.productKey } }
    var repeatMode by rememberSaveable(family.key) { mutableStateOf(false) }
    BackHandler { if (repeatMode) repeatMode = false else onBack() }
    Column(Modifier.fillMaxSize().background(p.background)) {
        SubScreenHeader(if (repeatMode) "Выбрать вариант" else family.title, { if (repeatMode) repeatMode = false else onBack() })
        Column(Modifier.weight(1f).padding(horizontal = UiMetrics.screenInset, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
            if (repeatMode) {
                FamilyVariantList(family, Modifier.weight(1f), onSelect = { row -> onBuy(row) })
            } else {
                Text("Покупок: " + purchases.size + " · " + tripCountLabel(closedTripCount(purchases)), color = p.textSecondary)
                if (purchases.any { it.total != null }) Text("Расходы: " + formatUiMoney(expenseSum(purchases)), style = UiTextStyles.bodyStrong)
                FreshCutSecondaryButton("Купить снова", { repeatMode = true }, enabled = family.rows.isNotEmpty())
                FreshCutSectionTitle("История по вариантам")
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                    items(actual.entries.sortedByDescending { (_, rows) -> rows.maxOf { it.at } }, key = { it.key }) { (key, rows) ->
                        val name = family.rows.firstOrNull { it.key == key }?.let(::familyRowName) ?: rows.maxBy { it.at }.name
                        FreshCutListRow(R.drawable.ic_package, name, "Покупок: " + rows.size,
                            value = if (rows.any { it.total != null }) formatUiMoney(expenseSum(rows)) else null,
                            onClick = { onVariant(key) })
                    }
                }
            }
        }
        navigation()
    }
}
