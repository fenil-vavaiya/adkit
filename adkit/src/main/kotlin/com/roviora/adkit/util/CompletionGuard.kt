package com.roviora.adkit.util

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Wraps a host callback so it fires exactly once, on the main thread, whatever path finishes first
 * (ad closed, skipped, timeout, Activity destroyed). Later calls are ignored.
 */
internal class CompletionGuard(private val label: String, callback: () -> Unit) {
    private val done = AtomicBoolean(false)

    @Volatile
    private var callback: (() -> Unit)? = callback

    val isCompleted: Boolean get() = done.get()

    /** @return true if this call fired the callback. */
    fun complete(reason: String): Boolean {
        if (!done.compareAndSet(false, true)) return false
        val cb = callback
        callback = null // release host references (Activity lambdas) as soon as possible
        Logger.d("$label done: $reason")
        if (cb != null) runOnMain(cb)
        return true
    }
}
