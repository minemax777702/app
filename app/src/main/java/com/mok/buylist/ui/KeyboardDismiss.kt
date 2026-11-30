package com.mok.buylist.ui

import android.content.Context
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import kotlin.math.abs

internal fun isVerticalKeyboardDismissGesture(dx: Float, dy: Float, touchSlop: Float): Boolean =
    abs(dy) > touchSlop && abs(dy) > abs(dx)

@Composable
internal fun rememberDismissKeyboard(): () -> Unit {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val view = LocalView.current
    return remember(keyboard, focus, view) {
        {
            focus.clearFocus(force = true)
            keyboard?.hide()
            val imm = view.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(view.windowToken, 0)
            Unit
        }
    }
}

/** Observe, never consume. Works at either scroll edge and with short results. */
internal fun Modifier.dismissKeyboardOnVerticalDrag(): Modifier = composed {
    val dismiss = rememberDismissKeyboard()
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    val onDrag = rememberUpdatedState {
        if (ime.getBottom(density) > 0) dismiss()
    }
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var decided = false
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                val delta = change.position - down.position
                if (!decided && (abs(delta.x) > viewConfiguration.touchSlop || abs(delta.y) > viewConfiguration.touchSlop)) {
                    decided = true
                    if (isVerticalKeyboardDismissGesture(delta.x, delta.y, viewConfiguration.touchSlop)) onDrag.value()
                }
            } while (event.changes.any { it.pressed })
        }
    }
}
