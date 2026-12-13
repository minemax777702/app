package com.mok.buylist.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Расчёт не блокирует кадр. Новые входные данные получают отдельное состояние:
 * результат отменённого расчёта не попадёт в другой товар или набор фильтров. */
@Composable
internal fun <T> catalogComputation(initial: T, vararg keys: Any?, compute: () -> T): State<T> {
    val result = remember(*keys) { mutableStateOf(initial) }
    LaunchedEffect(result) {
        result.value = withContext(Dispatchers.Default) { compute() }
    }
    return result
}
