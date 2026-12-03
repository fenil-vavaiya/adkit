package com.roviora.adkit.core

import java.util.concurrent.atomic.AtomicReference

/** One full-screen ad at a time across interstitial, rewarded, rewarded interstitial and app open. */
internal class FullscreenLock {
    private val holder = AtomicReference<String?>(null)

    val isHeld: Boolean get() = holder.get() != null
    val heldBy: String? get() = holder.get()

    fun tryAcquire(owner: String): Boolean = holder.compareAndSet(null, owner)

    fun release(owner: String) {
        holder.compareAndSet(owner, null)
    }
}
