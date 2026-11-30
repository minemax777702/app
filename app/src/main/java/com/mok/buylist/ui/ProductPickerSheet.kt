package com.mok.buylist.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import com.mok.buylist.ui.theme.LocalPalette

/** Shared search sheet geometry and keyboard dismissal; result actions belong to callers. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProductPickerSheet(
    onDismiss: () -> Unit,
    title: String,
    searchDragHandle: Boolean = false,
    content: @Composable ColumnScope.(() -> Unit) -> Unit,
) {
    val p = LocalPalette.current
    AppModalSheet(
        onDismissRequest = onDismiss,
        containerColor = p.sheet,
        contentColor = p.text,
        dragHandle = { if (searchDragHandle) SearchSheetDragHandle(onDismiss) else SheetDragHandle(onDismiss) },
        sheetGesturesEnabled = false,
    ) {
        val keyboard = LocalSoftwareKeyboardController.current
        val focus = LocalFocusManager.current
        val view = LocalView.current
        val dismissKeyboard = {
            focus.clearFocus(force = true)
            keyboard?.hide()
            val imm = view.context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                as? android.view.inputmethod.InputMethodManager
            imm?.hideSoftInputFromWindow(view.windowToken, 0)
            Unit
        }
        Column(Modifier.fillMaxWidth().imePadding().navigationBarsPadding().fillMaxHeight(0.98f)
            .padding(start = UiMetrics.screenInset, end = UiMetrics.screenInset, bottom = UiMetrics.screenInset),
            verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
            SheetHeader(title)
            content(dismissKeyboard)
        }
    }
}
