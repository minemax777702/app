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
    var verifiedMergeNotice by remember { mutableStateOf<String?>(null) }
    var cardEditor by remember { mutableStateOf<CatalogAdminProduct?>(null) }
    var selectedFamily by remember { mutableStateOf<String?>(null) }
    var editingFamilyTitle by remember { mutableStateOf<String?>(null) }
    var editingFamilyCover by remember { mutableStateOf<String?>(null) }
    var editingVariantFamily by remember { mutableStateOf<String?>(null) }
    var movingFamilyMember by remember { mutableStateOf<String?>(null) }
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
        if (familyState?.pending?.isNotEmpty() == true || familyState?.server?.canUndo == true) {
            FreshCutSecondaryButton("Отменить последнее объединение", {
                perform { issue = cloud.undoLatestFamilyConfirmation(); reload() }
            }, enabled = !busy)
        }
        val names = data.products.associateBy { it.key }
        val groups = families?.groups.orEmpty().entries.filter { (familyKey, members) ->
            val variants = members.mapNotNull(names::get)
            matchesProductSearch(families?.titles?.get(familyKey).orEmpty(), "", query) ||
                matchesProductSearch(productFamilyDisplayName(variants.map { it.name }), "", query) ||
                variants.any { matchesProductSearch(it.name, it.pack, query) || it.barcodes.any { code -> code.contains(query.trim()) } }
        }
        groups.take(limit).forEach { (key, members) ->
            val representative = families?.covers?.get(key)?.takeIf { it in members }?.let(names::get)
                ?: adminFamilyRepresentative(members.mapNotNull(names::get))
            val title = families?.titles?.get(key) ?: productFamilyDisplayName(members.mapNotNull { names[it]?.name })
            FreshCutListRow(R.drawable.ic_package, title, "Вариантов: ${members.size}", onClick = {
                if (!busy) selectedFamily = key
            }, leading = { representative?.let { AdminCatalogArtwork(it) } ?: LentaImage("", Modifier.size(UiMetrics.touchTarget)) })
        }
        if (groups.size > limit) FreshCutSecondaryButton("Показать ещё", { limit += 20 })
        val suggested = remember(data.products, families, query) {
            familySuggestions(data.products.map { FamilyCandidateItem(it.key, it.name, it.pack, it.weighted) },
                families?.excluded.orEmpty(), families?.groups.orEmpty(), families?.rejected.orEmpty(), families?.titles.orEmpty()).map { suggestion ->
                suggestion to suggestion.members.mapNotNull(names::get)
            }.filter { (_, variants) ->
                    variants.size >= 2 && (matchesProductSearch(productFamilyDisplayName(variants.map { it.name }), "", query) ||
                        variants.any { matchesProductSearch(it.name, it.pack, query) || it.barcodes.any { code -> code.contains(query.trim()) } }) &&
                        families?.groups.orEmpty().values.none { members -> variants.all { it.key in members } }
                }
        }
        if (suggested.isNotEmpty()) {
            FreshCutSectionTitle("Предложения")
            suggested.take(limit).forEach { (suggestion, variants) ->
                val representative = adminFamilyRepresentative(variants) ?: return@forEach
                val title = productFamilyDisplayName(variants.map { it.name })
                FreshCutListRow(R.drawable.ic_package, title, "Вариантов: ${variants.size} · ${familySuggestionLabel(suggestion)}", onClick = {
                    if (!busy) manualFamilyMembers = variants.mapTo(HashSet()) { it.key }
                }, leading = { AdminCatalogArtwork(representative) }, trailing = {
                    FreshCutToolbarAction(R.drawable.ic_trash, "Отклонить предложение", {
                        perform { cloud.adminMutateFamily("reject", suggestion.members) }
                    }, enabled = !busy)
                })
            }
            if (suggested.size > limit) FreshCutSecondaryButton("Показать ещё", { limit += 20 })
        }
        if (groups.isEmpty() && suggested.isEmpty()) FreshCutEmptyState(R.drawable.ic_package,
            if (families == null) "Группы ещё не синхронизированы" else "Группы не найдены",
            fillAvailable = false, compact = true)
    } else {
        verifiedMergeNotice?.let { Text(it, color = p.textSecondary, style = UiTextStyles.bodySmall) }
        if (data.verifiedProductMerges.isNotEmpty()) FreshCutSecondaryButton(
            "Объединить подтверждённые: ${data.verifiedProductMerges.size}", {
                perform {
                    val (merged, skipped) = cloud.adminMergeVerifiedProducts()
                    verifiedMergeNotice = "Объединено: $merged · Пропущено: $skipped"
                    reload()
                }
            }, enabled = !busy)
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
                titles = families?.titles.orEmpty(), covers = families?.covers.orEmpty(), variantTitles = families?.variantTitles.orEmpty(),
                onDismiss = { manualFamilyMembers = null },
                onConfirm = { members ->
                    perform {
                        cloud.adminMutateFamily("confirm_override", members)
                        manualFamilyMembers = null
                    }
                    null
                })
        }
    }
    selectedFamily?.let { familyKey ->
        val members = families?.groups?.get(familyKey).orEmpty()
        if (members.size >= 2) {
            AppSheet(onDismissRequest = { selectedFamily = null }, containerColor = p.sheet, required = busy,
                title = { SheetHeader(families?.titles?.get(familyKey) ?: productFamilyDisplayName(members.mapNotNull { member -> data.products.firstOrNull { it.key == member }?.name })) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                        if (familyKey in familyState?.server?.groups.orEmpty()) FreshCutSecondaryButton("Переименовать группу", {
                            editingFamilyTitle = familyKey
                            selectedFamily = null
                        }, enabled = !busy)
                        if (familyKey in familyState?.server?.groups.orEmpty()) {
                            FreshCutSecondaryButton("Выбрать обложку", { editingFamilyCover = familyKey; selectedFamily = null }, enabled = !busy)
                            FreshCutSecondaryButton("Названия вариантов", { editingVariantFamily = familyKey; selectedFamily = null }, enabled = !busy)
                        }
                        FreshCutSecondaryButton("Добавить варианты", {
                            selectedFamily = null
                            manualFamilyMembers = members
                        }, enabled = !busy)
                        members.mapNotNull { key -> data.products.firstOrNull { it.key == key } }.sortedBy { it.name }.forEach { row ->
                            FreshCutListRow(R.drawable.ic_package, families?.variantTitles?.get(row.key) ?: row.name,
                                listOf(if (row.key in families?.variantTitles.orEmpty()) row.name else "", row.pack, if (row.priceKopecks == null) "Цена не указана" else "").filter { it.isNotBlank() }.joinToString(" · "),
                                value = familySelectionPriceLabel(row.priceKopecks, row.weighted == true), showChevron = false,
                                leading = { AdminCatalogArtwork(row) },
                                trailing = {
                                    if (familyKey in familyState?.server?.groups.orEmpty()) Row {
                                        if (familyState?.server?.groups.orEmpty().keys.any { it != familyKey }) FreshCutToolbarAction(R.drawable.ic_plus, "Перенести в другую группу", {
                                            movingFamilyMember = row.key
                                            selectedFamily = null
                                        }, enabled = !busy)
                                        FreshCutToolbarAction(R.drawable.ic_trash, "Убрать из группы", {
                                        perform { cloud.adminMutateFamily("detach", setOf(row.key), familyKey); reload(); selectedFamily = null }
                                        }, enabled = !busy)
                                    }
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
    editingFamilyTitle?.let { familyKey ->
        val original = families?.titles?.get(familyKey) ?: productFamilyDisplayName(
            families?.groups?.get(familyKey).orEmpty().mapNotNull { member -> data.products.firstOrNull { it.key == member }?.name })
        var title by remember(familyKey) { mutableStateOf(original) }
        AppSheet(onDismissRequest = { editingFamilyTitle = null }, containerColor = p.sheet, required = busy,
            hasUnsavedChanges = title != original, title = { SheetHeader("Название группы") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                    SheetTextField(title, { title = it.take(120); issue = null }, "Название")
                    SheetFormError(issue)
                }
            },
            confirmButton = {
                SheetSaveAction(valid = title.isNotBlank() && title.trim() != original, busy = busy, onSave = {
                    perform {
                        cloud.adminMutateFamily("rename", setOf(title.trim()), familyKey)
                        editingFamilyTitle = null
                        selectedFamily = familyKey
                    }
                })
            })
    }
    editingFamilyCover?.let { familyKey ->
        val variants = families?.groups?.get(familyKey).orEmpty().mapNotNull { member -> data.products.firstOrNull { it.key == member } }.sortedBy { it.name }
        val original = families?.covers?.get(familyKey)
        var selected by remember(familyKey) { mutableStateOf(original) }
        ProductPickerSheet(onDismiss = { if (!busy) { editingFamilyCover = null; selectedFamily = familyKey } }, title = "Обложка группы") {
            FreshCutListRow(R.drawable.ic_package, "Автоматически", "Изображение варианта с известной ценой",
                selected = selected == null, showChevron = false, onClick = { selected = null })
            androidx.compose.foundation.lazy.LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                items(variants.size, key = { index -> variants[index].key }) { index ->
                    val row = variants[index]
                    FreshCutListRow(R.drawable.ic_package, row.name, row.pack, selected = selected == row.key, showChevron = false,
                        onClick = { selected = row.key }, leading = { AdminCatalogArtwork(row) })
                }
            }
            SheetFormError(issue)
            SheetSaveAction(valid = selected != original, busy = busy, onSave = {
                perform {
                    val cover = selected
                    if (cover == null) cloud.adminMutateFamily("clear_cover", family = familyKey)
                    else cloud.adminMutateFamily("set_cover", setOf(cover), familyKey)
                    editingFamilyCover = null
                    selectedFamily = familyKey
                }
            })
        }
    }
    editingVariantFamily?.let { familyKey ->
        val variants = families?.groups?.get(familyKey).orEmpty().mapNotNull { member -> data.products.firstOrNull { it.key == member } }.sortedBy { it.name }
        var target by remember(familyKey) { mutableStateOf<String?>(null) }
        val variant = variants.firstOrNull { it.key == target }
        val original = target?.let { families?.variantTitles?.get(it) }.orEmpty()
        var label by remember(target, original) { mutableStateOf(original) }
        AppSheet(onDismissRequest = { editingVariantFamily = null; selectedFamily = familyKey }, containerColor = p.sheet, required = busy,
            hasUnsavedChanges = label != original, title = { SheetHeader("Название варианта") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                    FilterSelect("Товар", variant?.name ?: "Выберите товар", variants.map { it.name }) { index -> target = variants.getOrNull(index)?.key }
                    if (variant != null) {
                        SheetTextField(label, { label = it.take(120); issue = null }, "Короткое название")
                        Text("Пустое поле возвращает исходное название. Чеки, архивы и карточка товара не изменяются.",
                            color = p.textSecondary, style = UiTextStyles.bodySmall)
                    }
                    SheetFormError(issue)
                }
            },
            confirmButton = {
                SheetSaveAction(valid = target != null && label.trim() != original, busy = busy, onSave = {
                    val member = target ?: return@SheetSaveAction
                    perform {
                        if (label.isBlank()) cloud.adminMutateFamily("clear_variant_title", family = member)
                        else cloud.adminMutateFamily("set_variant_title", setOf(label.trim()), member)
                        editingVariantFamily = null
                        selectedFamily = familyKey
                    }
                })
            })
    }
    movingFamilyMember?.let { member ->
        val targets = familyState?.server?.groups.orEmpty().entries.filter { member !in it.value }
        val labels = targets.map { (key, keys) -> families?.titles?.get(key) ?: productFamilyDisplayName(
            keys.mapNotNull { target -> data.products.firstOrNull { it.key == target }?.name }) }
        var target by remember(member) { mutableStateOf<String?>(null) }
        AppSheet(onDismissRequest = { movingFamilyMember = null }, containerColor = p.sheet, required = busy,
            title = { SheetHeader("Перенести товар") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                    FilterSelect("Группа", target?.let { key -> labels.getOrNull(targets.indexOfFirst { it.key == key }) }.orEmpty().ifBlank { "Выберите группу" },
                        labels) { index -> target = targets.getOrNull(index)?.key }
                    SheetFormError(issue)
                }
            },
            confirmButton = {
                SheetActionButton(enabled = !busy && target != null, onClick = {
                    val destination = target ?: return@SheetActionButton
                    perform {
                        cloud.adminMutateFamily("move", setOf(member), destination)
                        movingFamilyMember = null
                        selectedFamily = destination
                    }
                }) { Text("Перенести") }
            })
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
        var target by remember(candidate) { mutableStateOf(choices.firstOrNull { it.first.startsWith("lenta:") }?.first ?: choices[1].first) }
        var preview by remember(source, target) { mutableStateOf<ProductMergePlan?>(null) }
        AppSheet(onDismissRequest = { productMerge = null }, containerColor = p.sheet, required = busy,
            title = { SheetHeader("Объединить товары") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                    FilterSelect("Перенести из", labels[choices.indexOfFirst { it.first == source }], labels) { source = choices[it].first }
                    FilterSelect("Основной товар", labels[choices.indexOfFirst { it.first == target }], labels) { target = choices[it].first }
                    Text("Подтвердите, что это один товар и одна фасовка. Магазины, цены, штрихкоды и история сохранятся. Для товара Ленты сохраняется её артикул.", color = p.textSecondary, style = UiTextStyles.bodySmall)
                    preview?.let { plan ->
                        Text("Связей магазинов: ${plan.movedProducts} · Штрихкодов: ${plan.movedBarcodes}", color = p.text)
                        plan.conflictNames.forEach { Text(it, color = p.error) }
                    }
                    SheetFormError(issue)
                }
            },
            confirmButton = {
                val checked = preview
                SheetSaveAction(valid = source.startsWith("custom:") && source != target &&
                    (choices.none { it.first.startsWith("lenta:") } || target.startsWith("lenta:")) &&
                    (checked == null || checked.conflictNames.isEmpty()), busy = busy,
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
