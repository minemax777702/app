package com.mok.buylist.ui

import android.os.Build
import android.os.Trace
import android.util.Log
import java.util.concurrent.atomic.AtomicInteger

/** В трассу попадают только тип операции и длительность. Асинхронный
 * интервал допускает смену потока при ожидании Room. */
internal object ListPerformance {
    private val sequence = AtomicInteger()

    suspend fun <T> measure(operation: String, action: suspend () -> T): T {
        val tracing = Build.VERSION.SDK_INT >= 29 && Trace.isEnabled()
        val cookie = if (tracing) sequence.incrementAndGet() else 0
        val name = if (tracing) "BuyList.$operation" else ""
        if (Build.VERSION.SDK_INT >= 29 && tracing) Trace.beginAsyncSection(name, cookie)
        val start = System.nanoTime()
        try {
            return action()
        } finally {
            val elapsed = (System.nanoTime() - start) / 1_000_000L
            if (Build.VERSION.SDK_INT >= 29 && tracing) Trace.endAsyncSection(name, cookie)
            if (elapsed >= 100 || Log.isLoggable("BuyListTiming", Log.DEBUG)) {
                Log.i("BuyListTiming", "$operation ${elapsed}ms")
            }
        }
    }
}
