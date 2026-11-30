package com.mok.buylist.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.mok.buylist.R
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.ui.theme.UiTextStyles

/** Единое поле поиска; действия и IME определяет сценарий, а не оформление. */
@Composable
internal fun ProductSearch(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    hint: String = stringResource(R.string.products_search),
    compactActions: Boolean = false,
    capitalization: KeyboardCapitalization = KeyboardCapitalization.None,
    onSearch: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val p = LocalPalette.current
    val dismissKeyboard = rememberDismissKeyboard()
    val style = UiTextStyles.searchInput
    val shape = RoundedCornerShape(UiMetrics.controlRadius)
    Row(
        modifier.fillMaxWidth().heightIn(min = UiMetrics.searchHeight).clip(shape)
            .background(p.card).border(1.dp, p.controlOutline, shape)
            .padding(start = if (compactActions) 12.dp else 16.dp, end = if (compactActions) 2.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compactActions) UiMetrics.gap else UiMetrics.sectionGap),
    ) {
        Icon(painterResource(R.drawable.ic_search), null, Modifier.size(24.dp), tint = p.textSecondary)
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f),
            singleLine = true,
            textStyle = style.copy(color = p.text),
            cursorBrush = SolidColor(p.accent),
            keyboardOptions = KeyboardOptions(capitalization = capitalization, imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { if (onSearch != null) onSearch() else dismissKeyboard() }),
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text(hint, color = p.textSecondary,
                        style = if (compactActions) style else style.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal))
                    inner()
                }
            },
        )
        trailing?.invoke()
    }
}
