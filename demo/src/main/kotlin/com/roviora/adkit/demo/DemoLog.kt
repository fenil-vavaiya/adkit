package com.roviora.adkit.demo

import android.util.Log

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Process-wide harness log: survives rotation and Activity changes. Every AdKit callback the demo
 * passes goes through [counted], so a callback that fires twice is impossible to miss.
 */
object DemoLog {
    private val time = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val seq = AtomicInteger()
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines

    fun add(line: String) {
        Log.i("AdKitDemo", line) // mirrored to logcat for scripted checks
        val stamped = "${time.format(Date())}  $line"
        synchronized(this) { _lines.value = (_lines.value + stamped).takeLast(400) }
    }

    fun clear() = synchronized(this) { _lines.value = emptyList() }

    /** Wraps a callback: logs every invocation with its count for this call. */
    fun counted(call: String, name: String, then: () -> Unit = {}): () -> Unit {
        val id = seq.incrementAndGet()
        val count = AtomicInteger()
        add("call #$id $call")
        return {
            val n = count.incrementAndGet()
            add("call #$id $name ×$n${if (n > 1) "  ‼ FIRED MORE THAN ONCE" else ""}")
            then()
        }
    }
}
