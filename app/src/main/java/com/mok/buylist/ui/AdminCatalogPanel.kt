package com.mok.buylist.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mok.buylist.R
import com.mok.buylist.cloud.SupabaseCloud
import com.mok.buylist.data.*
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.ui.theme.UiTextStyles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

@Composable
internal fun AdminCatalogPanel(cloud: SupabaseCloud) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    var directory by remember { mutableStateOf<CatalogAdminDirectory?>(null) }
    var busy by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var tab by remember { mutableIntStateOf(0) }
    var limit by remember(query, tab) { mutableIntStateOf(20) }
    var editor by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<StoreAliasEntry?>(null) }
    var merge by remember { mutableStateOf<CatalogDuplicateCandidate?>(null) }
    var productMerge by remember { mutableStateOf<CatalogDuplicateCandidate?>(null) }
    var cardEditor by remember { mutableStateOf<CatalogAdminProduct?>(null) }
    var selectedFamily by remember { mutableStateOf<String?>(null) }
    var manualFamilyMembers by remember { mutableStateOf<Set<String>?>(null) }
    val accountDirectory by cloud.directory.collectAsStateWithLifecycle()
    val familyAccount by cloud.catalogFamilies.collectAsStateWithLifecycle()
    val uid = accountDirectory.me?.id
    val familyState = familyAccount?.takeIf { it.account == uid }
    val families = familyState?.visible
    LaunchedEffect(uid) {
        if (uid != null) { cloud.restoreCatalogFamilies(uid); cloud.signal() }
    }
    suspend fun reload() {
        directory = cloud.adminCatalogDirectory()
    }
    fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true; issue = null
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { issue = "Не удалось выполнить операцию. Обновите данные и повторите." }
            finally { busy = false }
        }
    }
    LaunchedEffect(cloud) {
        perform { reload() }
    }
    val data = directory
    FreshCutTabs(listOf("Продавцы", "Дубликаты", "Товары", "Варианты"), tab, { tab = it; query = "" })
    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
        ProductSearch(query, { query = it.take(200) }, Modifier.weight(1f), hint = when (tab) {
            0 -> "Поиск продавцов"
            1 -> "Поиск дубликатов"
            2 -> "Поиск товаров"
            else -> "Поиск вариантов"
        })
        if (tab == 3) FreshCutToolbarAction(R.drawable.ic_plus, "Создать группу",
            { manualFamilyMembers = emptySet() },
            enabled = !busy && data?.products.orEmpty().count {
                it.key !in families?.excluded.orEmpty()
            } >= 2)
    }
    FreshCutSecondaryButton(if (busy) "Загрузка…" else "Обновить", { perform { reload() } }, enabled = !busy)
    SheetFormError(issue)
    if (data == null) {
        if (busy) FreshCutLoading("Загрузка каталога…", compact = true)
        return
    }
    val activeStores = data.stores.filterNot { it.deleted }
    if (tab == 0) {
        FreshCutCreateAction("Добавить соответствие", { editing = null; editor = true }, enabled = !busy && activeStores.isNotEmpty())
        val rows = data.aliases.filter { alias ->
            val storeName = data.stores.firstOrNull { it.id == alias.storeId }?.name.orEmpty()
            alias.key.contains(query.trim(), true) || storeName.contains(query.trim(), true)
        }
        rows.take(limit).forEach { alias ->
            val store = data.stores.firstOrNull { it.id == alias.storeId }
            val subtitle = when {
                alias.deleted -> "Отключено"
                store == null || store.deleted -> "Магазин удалён"
                else -> store.name
            }
            FreshCutListRow(R.drawable.ic_store, alias.key, subtitle, onClick = {
                if (!busy) { editing = alias; editor = true }
            })
        }
        if (rows.isEmpty()) FreshCutEmptyState(R.drawable.ic_store, "Соответствия не найдены", fillAvailable = false, compact = true)
        if (rows.size > limit) FreshCutSecondaryButton("Показать ещё", { limit += 20 })
    } else if (tab == 2) {
        val rows = data.products.filter { product ->
            product.name.contains(query.trim(), true) || product.barcodes.any { it.contains(query.trim()) }
        }
        rows.take(limit).forEach { product ->
            FreshCutListRow(R.drawable.ic_package, product.name,
                listOf(if (product.lockedFields.isEmpty()) "Редактировать карточку" else "Есть исправления администратора",
                    if (product.priceKopecks == null) "Цена не указана" else "").filter { it.isNotBlank() }.joinToString(" · "),
                value = familySelectionPriceLabel(product.priceKopecks, product.weighted == true),
                onClick = { if (!busy) { issue = null; cardEditor = product } },
                leading = { AdminCatalogArtwork(product) })
        }
        if (rows.isEmpty()) FreshCutEmptyState(R.drawable.ic_package, "Товары не найдены", fillAvailable = false, compact = true)
        if (rows.size > limit) FreshCutSecondaryButton("Показать ещё", { limit += 20 })
    } else if (tab == 3) {
        val names = data.products.associateBy { it.key }
        val groups = families?.groups.orEmpty().entries.filter { (_, members) ->
            val variants = members.mapNotNull(names::get)
            matchesProductSearch(productFamilyDisplayName(variants.map { it.name }), "", query) ||
                variants.any { matchesProductSearch(it.name, it.pack, query) || it.barcodes.any { code -> code.contains(query.trim()) } }
        }
        groups.take(limit).forEach { (key, members) ->
            val representative = adminFamilyRepresentative(members.mapNotNull(names::get))
            val title = productFamilyDisplayName(members.mapNotNull { names[it]?.name })
            FreshCutListRow(R.drawable.ic_package, title, "Вариантов: ${members.size}", onClick = {
                if (!busy) selectedFamily = key
            }, leading = { representative?.let { AdminCatalogArtwork(it) } ?: LentaImage("", Modifier.size(UiMetrics.touchTarget)) })
        }
        if (groups.size > limit) FreshCutSecondaryButton("Показать ещё", { limit += 20 })
        val suggested = remember(data.products, families, query) {
            data.products.filter { it.key !in families?.excluded.orEmpty() }
                .mapNotNull { row -> productFamilyCandidateKey(row.name, row.pack, row.weighted)?.let { it to row } }
                .groupBy({ it.first }, { it.second }).values.filter { variants ->
                    variants.size >= 2 && (matchesProductSearch(productFamilyDisplayName(variants.map { it.name }), "", query) ||
                        variants.any { matchesProductSearch(it.name, it.pack, query) || it.barcodes.any { code -> code.contains(query.trim()) } }) &&
                        families?.groups.orEmpty().values.none { members -> variants.all { it.key in members } }
                }
        }
        if (suggested.isNotEmpty()) {
            FreshCutSectionTitle("Предложения")
            suggested.take(limit).forEach { variants ->
                val representative = adminFamilyRepresentative(variants) ?: return@forEach
                val title = productFamilyDisplayName(variants.map { it.name })
                FreshCutListRow(R.drawable.ic_package, title, "Вариантов: ${variants.size}", onClick = {
                    if (!busy) manualFamilyMembers = variants.mapTo(HashSet()) { it.key }
                }, leading = { AdminCatalogArtwork(representative) })
            }
            if (suggested.size > limit) FreshCutSecondaryButton("Показать ещё", { limit += 20 })
        }
        if (groups.isEmpty() && suggested.isEmpty()) FreshCutEmptyState(R.drawable.ic_package,
            if (families == null) "Группы ещё не синхронизированы" else "Группы не найдены",
            fillAvailable = false, compact = true)
        val excluded = families?.excluded.orEmpty().mapNotNull { names[it] }.filter { it.name.contains(query.trim(), true) }
        if (excluded.isNotEmpty()) {
            FreshCutSectionTitle("Исключённые варианты")
            excluded.take(limit).forEach { row ->
                FreshCutListRow(R.drawable.ic_package, row.name, "Исключён из группировки", showChevron = false,
                    leading = { AdminCatalogArtwork(row) })
            }
            FreshCutSecondaryButton("Вернуть исключённые варианты", {
                perform { cloud.adminMutateFamily("restore"); reload() }
            }, enabled = !busy)
        }
    } else {
        val rows = data.duplicates.filter { it.names.any { name -> name.contains(query.trim(), true) } }
        rows.take(limit).forEach { candidate ->
            AppCard {
                Text(candidate.label, color = p.text, style = UiTextStyles.bodyStrong)
                Text(if (candidate.kind == "store") "Магазины" else "Товары", color = p.textSecondary, style = UiTextStyles.caption)
                candidate.names.forEach { Text(it, color = p.text, style = UiTextStyles.body) }
                if (candidate.kind == "store") FreshCutSecondaryButton("Объединить магазины", { merge = candidate }, enabled = !busy)
                else FreshCutSecondaryButton("Объединить товары", { productMerge = candidate }, enabled = !busy)
            }
        }
        if (rows.isEmpty()) FreshCutEmptyState(R.drawable.ic_package, "Дубликаты не найдены", fillAvailable = false, compact = true)
        if (rows.size > limit) FreshCutSecondaryButton("Показать ещё", { limit += 20 })
    }
    manualFamilyMembers?.let { initial ->
        val manualProducts = remember(data.products) {
            data.products.map { row -> FamilySelectionProduct(row.key, row.name, row.pack, row.weighted == true,
                row.barcodes, row.storeNames.joinToString(" · "), row.priceKopecks?.let(::formatUiMoney),
                row.imageUrl, row.magnitArticle, row.priceKopecks) }
        }
        androidx.compose.runtime.key(uid, initial) {
            ManualProductFamilySheet(manualProducts, families?.groups.orEmpty(), families?.excluded.orEmpty(), initial,
                onDismiss = { manualFamilyMembers = null },
                onConfirm = { members ->
                    val error = cloud.queueCatalogFamily(members)
                    if (error == null) manualFamilyMembers = null
                    error
                })
        }
    }
    selectedFamily?.let { familyKey ->
        val members = families?.groups?.get(familyKey).orEmpty()
        if (members.size >= 2) {
            AppSheet(onDismissRequest = { selectedFamily = null }, containerColor = p.sheet, required = busy,
                title = { SheetHeader("Варианты товара") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                        FreshCutSecondaryButton("Добавить варианты", {
                            selectedFamily = null
                            manualFamilyMembers = members
                        }, enabled = !busy)
                        members.mapNotNull { key -> data.products.firstOrNull { it.key == key } }.sortedBy { it.name }.forEach { row ->
                            FreshCutListRow(R.drawable.ic_package, row.name,
                                listOf(row.pack, if (row.priceKopecks == null) "Цена не указана" else "").filter { it.isNotBlank() }.joinToString(" · "),
                                value = familySelectionPriceLabel(row.priceKopecks, row.weighted == true), showChevron = false,
                                leading = { AdminCatalogArtwork(row) },
                                trailing = {
                                    if (familyKey in familyState?.server?.groups.orEmpty()) FreshCutToolbarAction(R.drawable.ic_trash, "Исключить из группы", {
                                        perform { cloud.adminMutateFamily("exclude", setOf(row.key)); reload(); selectedFamily = null }
                                    }, enabled = !busy)
                                })
                        }
                        SheetFormError(issue)
                    }
                },
                confirmButton = {
                    if (familyKey in familyState?.server?.groups.orEmpty()) SheetActionButton(enabled = !busy, onClick = {
                        perform { cloud.adminMutateFamily("ungroup", family = familyKey); reload(); selectedFamily = null }
                    }) { Text("Разгруппировать") }
                })
        }
    }
    cardEditor?.let { product ->
        var name by remember(product) { mutableStateOf(product.name) }
        var pack by remember(product) { mutableStateOf(product.pack) }
        var weighted by remember(product) { mutableStateOf(product.weighted) }
        var barcodeText by remember(product) { mutableStateOf(product.barcodes.sorted().joinToString(" ")) }
        val codes = barcodeText.split(Regex("[,;\\s]+")).filter { it.isNotBlank() }.toSet()
        val valid = name.trim().isNotBlank() && (name == product.name || name.trim().length <= 200) &&
            pack.length <= 200 && codes.size <= 100 && codes.all(::validProductBarcode)
        val patch = buildJsonObject {
            if (name.trim() != product.name) put("name", name.trim())
            if (product.key.startsWith("lenta:") && pack.trim() != product.pack) put("pack", pack.trim())
            if (weighted != product.weighted && weighted != null) put("weighted", weighted!!)
            if (codes != product.barcodes) put("barcodes", JsonArray(codes.sorted().map(::JsonPrimitive)))
        }
        AppSheet(onDismissRequest = { cardEditor = null }, containerColor = p.sheet, required = busy,
            hasUnsavedChanges = patch.isNotEmpty(), title = { SheetHeader("Редактировать товар") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                    SheetTextField(name, { name = it; issue = null }, "Название товара")
                    if (product.key.startsWith("lenta:")) SheetTextField(pack, { pack = it; issue = null }, "Фасовка")
                    FilterSelect("Тип товара", when (weighted) {
                        true -> "Весовой"; false -> "Штучный"; null -> "Не указан"
                    }, listOf("Штучный", "Весовой")) { weighted = it == 1 }
                    SheetTextField(barcodeText, { barcodeText = it.take(1600); issue = null }, "Штрихкоды через пробел")
                    if (weighted != product.weighted) Text("Проверьте единицы текущих цен после изменения типа продажи. История покупок не изменится.",
                        color = p.textSecondary, style = UiTextStyles.bodySmall)
                    Text("Только изменённые поля получат приоритет администратора. Цены не блокируются.",
                        color = p.textSecondary, style = UiTextStyles.bodySmall)
                    if (product.lockedFields.isNotEmpty() && patch.isEmpty()) {
                        FreshCutSecondaryButton("Снять приоритет карточки", {
                            perform {
                                cloud.adminSaveCatalogCard(data.revision, product.key, buildJsonObject {
                                    put("release_fields", JsonArray(product.lockedFields.sorted().map(::JsonPrimitive)))
                                })
                                reload(); cardEditor = null
                            }
                        }, enabled = !busy)
                    }
                    SheetFormError(issue)
                }
            },
            confirmButton = {
                SheetSaveAction(valid = valid && patch.isNotEmpty(), busy = busy, onSave = {
                    perform {
                        cloud.adminSaveCatalogCard(data.revision, product.key, patch)
                        reload(); cardEditor = null
                    }
                })
            })
    }
    merge?.let { candidate ->
        val choices = activeStores.filter { it.id in candidate.keys && it.id != lentaStoreId() }
        var source by remember(candidate) { mutableStateOf(choices.firstOrNull()?.id.orEmpty()) }
        var target by remember(candidate) { mutableStateOf(choices.getOrNull(1)?.id.orEmpty()) }
        var preview by remember(source, target) { mutableStateOf<StoreMergePlan?>(null) }
        val valid = source.isNotBlank() && target.isNotBlank() && source != target
        AppSheet(onDismissRequest = { merge = null }, containerColor = p.sheet, required = busy,
            title = { SheetHeader("Объединить магазины") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                    FilterSelect("Перенести из", choices.firstOrNull { it.id == source }?.name.orEmpty(), choices.map { it.name }) {
                        source = choices[it].id
                    }
                    FilterSelect("Перенести в", choices.firstOrNull { it.id == target }?.name.orEmpty(), choices.map { it.name }) {
                        target = choices[it].id
                    }
                    Text("Товары и цены будут перенесены. Исходный магазин будет скрыт; история покупок сохранится.", color = p.textSecondary, style = UiTextStyles.bodySmall)
                    preview?.let { plan ->
                        Text("Связей для переноса: ${plan.movedProducts}", color = p.text)
                        if (plan.conflictNames.isNotEmpty()) {
                            Text("Разные цены. Сначала устраните конфликт:", color = p.error)
                            plan.conflictNames.forEach { Text(it, color = p.text) }
                        }
                    }
                    SheetFormError(issue)
                }
            },
            confirmButton = {
                val checked = preview
                SheetSaveAction(valid = valid && (checked == null || checked.conflictNames.isEmpty()), busy = busy,
                    label = if (checked == null) "Проверить" else "Объединить", onSave = {
                        val from = source; val to = target
                        perform {
                            val plan = cloud.adminMergeStores(from, to, checked == null)
                            preview = plan
                            if (checked != null && plan.conflictNames.isEmpty()) { reload(); merge = null }
                        }
                    })
            })
    }
    productMerge?.let { candidate ->
        val choices = candidate.keys.zip(candidate.names)
        // Show a short identifier even when names are identical.
        val labels = choices.map { (key, name) -> "$name · ${key.takeLast(8)}" }
        var source by remember(candidate) { mutableStateOf(choices.first().first) }
        var target by remember(candidate) { mutableStateOf(choices[1].first) }
        var preview by remember(source, target) { mutableStateOf<ProductMergePlan?>(null) }
        AppSheet(onDismissRequest = { productMerge = null }, containerColor = p.sheet, required = busy,
            title = { SheetHeader("Объединить товары") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                    FilterSelect("Перенести из", labels[choices.indexOfFirst { it.first == source }], labels) { source = choices[it].first }
                    FilterSelect("Основной товар", labels[choices.indexOfFirst { it.first == target }], labels) { target = choices[it].first }
                    Text("Подтвердите, что это один товар и одна фасовка. Архивные покупки не будут изменены.", color = p.textSecondary, style = UiTextStyles.bodySmall)
                    preview?.let { plan ->
                        Text("Связей магазинов: ${plan.movedProducts} · Штрихкодов: ${plan.movedBarcodes}", color = p.text)
                        plan.conflictNames.forEach { Text(it, color = p.error) }
                    }
                    SheetFormError(issue)
                }
            },
            confirmButton = {
                val checked = preview
                SheetSaveAction(valid = source != target && (checked == null || checked.conflictNames.isEmpty()), busy = busy,
                    label = if (checked == null) "Проверить" else "Объединить", onSave = {
                        val from = source; val to = target
                        perform {
                            val plan = cloud.adminMergeProducts(from, to, checked == null)
                            preview = plan
                            if (checked != null && plan.conflictNames.isEmpty()) { reload(); productMerge = null }
                        }
                    })
            })
    }
    if (editor) {
        val row = editing
        var seller by remember(row) { mutableStateOf(row?.key.orEmpty()) }
        var storeId by remember(row) { mutableStateOf(row?.storeId.orEmpty()) }
        var disabled by remember(row) { mutableStateOf(row?.deleted ?: false) }
        var localIssue by remember(row) { mutableStateOf<String?>(null) }
        val key = receiptNameKey(seller)
        val valid = key.length in 1..200 && (disabled && row != null || activeStores.any { it.id == storeId })
        AppSheet(onDismissRequest = { editor = false }, containerColor = p.sheet, required = busy,
            hasUnsavedChanges = seller != row?.key.orEmpty() || storeId != row?.storeId.orEmpty() || disabled != (row?.deleted ?: false),
            title = { SheetHeader(if (row == null) "Новое соответствие" else "Соответствие продавца") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                    if (row == null) SheetTextField(seller, { seller = it.take(200) }, "Название продавца")
                    else Text(row.key, color = p.text, style = UiTextStyles.bodyStrong)
                    FilterSelect("Магазин", activeStores.firstOrNull { it.id == storeId }?.name ?: "Выберите магазин",
                        listOf("Выберите магазин") + activeStores.map { it.name }) { index ->
                        storeId = activeStores.getOrNull(index - 1)?.id.orEmpty()
                    }
                    if (row != null) {
                        FilterSelect("Состояние", if (disabled) "Отключено" else "Активно", listOf("Активно", "Отключено")) {
                            disabled = it == 1
                        }
                    }
                    SheetFormError(localIssue)
                }
            },
            confirmButton = {
                SheetSaveAction(valid = valid, busy = busy, onSave = {
                    perform {
                        try {
                            cloud.adminSaveStoreAlias(key, storeId, disabled, row?.updatedAt)
                            reload(); editor = false
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { localIssue = "Не удалось сохранить. Возможно, соответствие уже изменено." }
                    }
                })
            })
    }
}

@Composable
private fun AdminCatalogArtwork(product: CatalogAdminProduct) {
    CatalogIdentityArtwork(product.key, product.name, product.imageUrl, product.magnitArticle,
        Modifier.size(UiMetrics.touchTarget))
}
