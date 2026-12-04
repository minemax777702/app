package com.mok.buylist.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import com.mok.buylist.R
import com.mok.buylist.data.matchesProductSearch
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.ui.theme.UiTextStyles

internal data class FamilySelectionProduct(
    val key: String,
    val name: String,
    val pack: String,
    val weighted: Boolean,
    val barcodes: Set<String> = emptySet(),
    val stores: String = "",
    val price: String? = null,
    val imageUrl: String = "",
    val magnitArticle: String? = null,
    val priceKopecks: Long? = null,
)

internal fun familySelectionPriceLabel(price: Long?, weighted: Boolean): String? =
    price?.let { formatUiMoney(it) + if (weighted) "/кг" else "" }

internal data class FamilySelectionEntry(
    val key: String,
    val products: List<FamilySelectionProduct>,
    val members: Set<String> = products.mapTo(HashSet()) { it.key },
    val customTitle: String? = null,
    val coverKey: String? = null,
    val variantTitles: Map<String, String> = emptyMap(),
) {
    private val cheapest = products.minWith(compareBy<FamilySelectionProduct> { it.priceKopecks == null }
        .thenBy { it.priceKopecks ?: Long.MAX_VALUE }.thenBy { it.key })
    val representative = products.firstOrNull { it.key == coverKey } ?: cheapest
    val title: String = customTitle ?: if (members.size > 1) productFamilyDisplayName(products.map { it.name })
        else products.single().name
    val subtitle: String = if (members.size > 1) "Вариантов: ${members.size}"
        else listOf(products.single().pack.ifBlank { if (products.single().weighted) "Весовой товар" else "" }, products.single().stores).filter { it.isNotBlank() }.distinct().joinToString(" · ")
    val priceLabel: String? = if (members.size == 1) {
        familySelectionPriceLabel(representative.priceKopecks, representative.weighted) ?: representative.price
    } else if (products.map { it.weighted }.distinct().size == 1 && products.all { it.priceKopecks != null }) {
        familySelectionPriceLabel(cheapest.priceKopecks, cheapest.weighted)?.let { "от $it" }
    } else null
    val details: String = if (members.size > 1) {
        subtitle + " · " + products.joinToString("; ") { product ->
            (variantTitles[product.key] ?: product.name) + " — " + (familySelectionPriceLabel(product.priceKopecks, product.weighted)
                ?: product.price ?: "цена не указана")
        }
    } else if (priceLabel == null) listOf(subtitle, "Цена не указана").filter { it.isNotBlank() }.joinToString(" · ")
    else subtitle
    fun matches(query: String): Boolean = query.isBlank() || matchesProductSearch(title, "", query) || products.any { row ->
        matchesProductSearch(row.name, row.pack, query) ||
            variantTitles[row.key]?.let { matchesProductSearch(it, "", query) } == true ||
            row.stores.contains(query.trim(), true) ||
            row.barcodes.any { it.contains(query.trim()) }
    }
}

/** Existing groups are selected as a whole; neither choosing nor unchoosing
 * an entry removes a member from its existing family. */
internal fun familySelectionEntries(
    products: List<FamilySelectionProduct>,
    groups: Map<String, Set<String>>,
    excluded: Set<String>,
    titles: Map<String, String> = emptyMap(),
    covers: Map<String, String> = emptyMap(),
    variantTitles: Map<String, String> = emptyMap(),
): List<FamilySelectionEntry> {
    val available = products.filter { it.key !in excluded }.associateBy { it.key }
    val grouped = groups.values.flatten().toSet()
    val entries = groups.entries.mapNotNull { (key, members) ->
        val visibleMembers = members.mapNotNull(available::get).sortedBy { it.name }
        if (members.size < 2 || visibleMembers.isEmpty() || members.any(excluded::contains)) null
        else FamilySelectionEntry(key, visibleMembers, members, titles[key], covers[key], variantTitles)
    } + available.values.filter { it.key !in grouped }.map { FamilySelectionEntry(it.key, listOf(it)) }
    return entries.sortedWith(compareBy<FamilySelectionEntry> { it.title.lowercase(java.util.Locale.ROOT) }.thenBy { it.key })
}

/** Expand any touched existing family before confirmation (including proposals). */
internal fun expandedFamilySelection(groups: Map<String, Set<String>>, selection: Set<String>): Set<String> {
    var result = selection
    do {
        val next = result + groups.values.filter { members -> members.any(result::contains) }.flatten()
        if (next == result) return result
        result = next
    } while (true)
}

@Composable
internal fun ManualProductFamilySheet(
    products: List<FamilySelectionProduct>,
    groups: Map<String, Set<String>>,
    excluded: Set<String>,
    initialMembers: Set<String>,
    onDismiss: () -> Unit,
    onConfirm: (Set<String>) -> String?,
    titles: Map<String, String> = emptyMap(),
    covers: Map<String, String> = emptyMap(),
    variantTitles: Map<String, String> = emptyMap(),
) {
    val p = LocalPalette.current
    val entries = remember(products, groups, excluded, titles, covers, variantTitles) { familySelectionEntries(products, groups, excluded, titles, covers, variantTitles) }
    var selected by remember(initialMembers) { mutableStateOf(initialMembers) }
    var query by rememberSaveable { mutableStateOf("") }
    var issue by remember { mutableStateOf<String?>(null) }
    val expanded = remember(selected, groups) { expandedFamilySelection(groups, selected) }
    val allowed = remember(entries) { entries.flatMap { it.members }.toSet() }
    val existingGroup = groups.values.any { it == expanded }
    val valid = expanded.size in 2..100 && allowed.containsAll(expanded) && !existingGroup
    val visible = remember(entries, query, expanded) {
        entries.filter { it.matches(query) || it.members.any(expanded::contains) }
            .sortedByDescending { it.members.any(expanded::contains) }
    }
    ProductPickerSheet(onDismiss, if (initialMembers.isEmpty()) "Создать группу" else "Объединить варианты") { dismissKeyboard ->
        ProductSearch(query, { query = it.take(200); issue = null }, hint = "Название или штрихкод")
        Text("Выбрано товаров: ${expanded.size}", color = p.text, style = UiTextStyles.bodyStrong)
        Text("Цены, штрихкоды и история останутся отдельными. Существующие группы выбираются целиком.",
            color = p.textSecondary, style = UiTextStyles.bodySmall)
        if (expanded.isNotEmpty() && !allowed.containsAll(expanded))
            SheetFormError("Некоторые выбранные товары недоступны. Закройте окно и повторите выбор.")
        if (expanded.size > 100) SheetFormError("В группе не может быть больше 100 выбранных товаров.")
        SheetFormError(issue)
        if (visible.isEmpty()) {
            FreshCutEmptyState(R.drawable.ic_package, "Товары не найдены", modifier = Modifier.weight(1f))
        } else LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
            items(visible, key = { it.key }) { entry ->
                val checked = expanded.containsAll(entry.members)
                FreshCutListRow(R.drawable.ic_package, entry.title, entry.details,
                    value = entry.priceLabel, selected = checked, showChevron = false,
                    leading = { entry.representative.let { product ->
                        CatalogIdentityArtwork(product.key, product.name, product.imageUrl, product.magnitArticle,
                            Modifier.size(UiMetrics.touchTarget))
                    } },
                    onClick = {
                        issue = null
                        val next = if (checked) expanded - entry.members else expanded + entry.members
                        if (next.size <= 100) selected = next else issue = "Выберите не более 100 товаров"
                    })
            }
        }
        SheetActionButton(enabled = valid, onClick = {
            dismissKeyboard()
            issue = onConfirm(expanded)
        }) { Text("Объединить варианты") }
    }
}
