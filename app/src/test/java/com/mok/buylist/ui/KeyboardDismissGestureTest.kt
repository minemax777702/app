package com.mok.buylist.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardDismissGestureTest {
    @Test fun verticalMotionPastTouchSlopDismissesInBothDirections() {
        assertTrue(isVerticalKeyboardDismissGesture(2f, 20f, 8f))
        assertTrue(isVerticalKeyboardDismissGesture(2f, -20f, 8f))
    }

    @Test fun tapSmallMotionAndHorizontalSwipeDoNotDismiss() {
        assertFalse(isVerticalKeyboardDismissGesture(0f, 0f, 8f))
        assertFalse(isVerticalKeyboardDismissGesture(1f, 8f, 8f))
        assertFalse(isVerticalKeyboardDismissGesture(40f, 20f, 8f))
        assertFalse(isVerticalKeyboardDismissGesture(-30f, -30f, 8f))
    }
}
