package com.mok.buylist.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Keeps the last complete result while recalculating within the same screen scope. */
internal class CatalogCalculation<T>(private val initial: T) : State<T> {
    private data class Completed<T>(val value: T)
    private val completed = mutableStateOf<Completed<T>?>(null)

    override val value: T
        get() {
            val current = completed.value
            return if (current == null) initial else current.value
        }

    val isReady: Boolean get() = completed.value != null

    internal fun publish(value: T) {
        completed.value = Completed(value)
    }
}

/** Input changes cancel the previous effect without clearing its last complete result.
 * A different entity/account scope starts with a fresh state.
 */
@Composable
internal fun <T> catalogComputation(
    initial: T,
    vararg keys: Any?,
    resetKey: Any? = Unit,
    ready: Boolean = true,
    compute: () -> T,
): CatalogCalculation<T> {
    val result = remember(resetKey) { CatalogCalculation(initial) }
    LaunchedEffect(result, ready, *keys) {
        if (ready) {
            val next = withContext(Dispatchers.Default) { compute() }
            result.publish(next)
        }
    }
    return result
}
