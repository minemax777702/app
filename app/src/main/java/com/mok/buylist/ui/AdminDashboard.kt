package com.mok.buylist.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import com.mok.buylist.ui.theme.UiTextStyles
import com.mok.buylist.cloud.CloudPerson
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mok.buylist.R
import com.mok.buylist.ui.theme.LocalPalette

private data class AdminDestination(val label: String, val value: String, val icon: Int, val subtitle: String = label)

@Composable
internal fun AdminDashboard(people: Int, groups: Int, lists: Int, onSelect: (Int) -> Unit) {
    val destinations = listOf(
        AdminDestination("Пользователи", people.toString(), R.drawable.ic_user_round),
        AdminDestination("Группы", groups.toString(), R.drawable.ic_group),
        AdminDestination("Списки", lists.toString(), R.drawable.ic_list_check),
        AdminDestination("MCP", "MCP", R.drawable.ic_sync, "Диагностика"),
        AdminDestination("Каталог", "Каталог", R.drawable.ic_store, "Магазины и товары"),
        AdminDestination("API проверки чека", "API", R.drawable.ic_receipt, "Проверка чека"),
        AdminDestination("Категории расходов", "Расходы", R.drawable.ic_chart, "Настройки учёта"),
    )
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // На узком экране и при крупном шрифте используем одну колонку,
        // чтобы длинное слово не разрывалось внутри вкладки.
        val columns = if (maxWidth < 300.dp || LocalDensity.current.fontScale > UiMetrics.stackedFontScale) 1 else 2
        Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
            destinations.indices.chunked(columns).forEach { indices ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                    indices.forEach { index ->
                        AdminTile(destinations[index], { onSelect(index) }, Modifier.weight(1f))
                    }
                    repeat(columns - indices.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun AdminTile(destination: AdminDestination, onClick: () -> Unit, modifier: Modifier) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(UiMetrics.compactCardRadius)
    Column(
        modifier.heightIn(min = 110.dp).clip(shape)
            .background(p.card)
            .border(1.dp, p.line, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = destination.label }
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(painterResource(destination.icon), null, Modifier.size(22.dp),
            tint = p.textSecondary)
        Text(destination.value, color = p.text, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
        Text(destination.subtitle, color = p.textSecondary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

/** Grouped user row: role is always visible; the lock stays at the trailing edge. */
@Composable
internal fun AdminUserRow(person: CloudPerson, onClick: (() -> Unit)?) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(painterResource(R.drawable.ic_user_round), null, Modifier.size(24.dp), tint = p.text)
        AppRowText(person.name, if (person.admin) "Администратор" else "Пользователь",
            modifier = Modifier.weight(1f))
        if (!person.active) Icon(painterResource(R.drawable.ic_lock), "Заблокирован", Modifier.size(24.dp), tint = p.textSecondary)
    }
}

@Composable
internal fun AdminSectionHeader(title: String, searchHint: String, createLabel: String, query: String,
    onQuery: (String) -> Unit, enabled: Boolean, onCreate: () -> Unit) {
    val p = LocalPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
        if (title.isNotBlank()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                FreshCutSectionTitle(title, Modifier.weight(1f))
                FreshCutToolbarAction(R.drawable.ic_plus, createLabel, onCreate, enabled = enabled, quiet = true)
            }
            ProductSearch(query, onQuery, hint = searchHint)
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                Box(Modifier.weight(1f)) { ProductSearch(query, onQuery, hint = searchHint) }
                FreshCutToolbarAction(R.drawable.ic_plus, createLabel, onCreate, enabled = enabled, quiet = true)
            }
        }
    }
}

internal fun adminSectionTitle(section: Int): String = when (section) {
    0 -> "Пользователи"
    1 -> "Группы"
    2 -> "Списки"
    3 -> "Диагностика MCP"
    4 -> "Каталог"
    6 -> "Категории расходов"
    else -> "Администрирование"
}
