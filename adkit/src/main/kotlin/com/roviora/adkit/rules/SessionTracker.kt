package com.roviora.adkit.rules

import com.roviora.adkit.util.Clock

/**
 * Sessions: a new one starts on process start or when the app returns after at least
 * `session_timeout_min` in the background. Also tracks first-open time for the new-user grace.
 */
internal class SessionTracker(
    private val clock: Clock,
    private val store: KeyValueStore,
    private val timeoutMinutes: () -> Int,
) {
    @Volatile
    private var backgroundSince: Long = 0L

    /** 1-based number of the current session over the install's lifetime. */
    val sessionNumber: Long get() = store.getLong(K_COUNT)
    val sessionStartMillis: Long get() = store.getLong(K_START)
    val firstOpenMillis: Long
        get() = store.getLong(K_FIRST).takeIf { it > 0 } ?: clock.now().also { store.putLong(K_FIRST, it) }

    /** Millis spent in the background before the latest return to foreground (0 if unknown). */
    @Volatile
    var lastBackgroundDurationMillis: Long = 0L
        private set

    val isInBackground: Boolean get() = backgroundSince > 0

    fun onProcessStart() = newSession()

    fun onBackground() {
        backgroundSince = clock.now()
    }

    /** @return true if this return started a new session. */
    fun onForeground(): Boolean {
        val since = backgroundSince
        backgroundSince = 0L
        if (since <= 0) return false
        lastBackgroundDurationMillis = (clock.now() - since).coerceAtLeast(0)
        return if (lastBackgroundDurationMillis >= timeoutMinutes() * 60_000L) {
            newSession(); true
        } else false
    }

    fun newSession() {
        firstOpenMillis // make sure it is recorded
        store.putLong(K_COUNT, sessionNumber + 1)
        store.putLong(K_START, clock.now())
    }

    /** Simulator: forget everything, as if freshly installed, and start session 1. */
    fun becomeNewUser() {
        store.putLong(K_COUNT, 0)
        store.putLong(K_FIRST, clock.now())
        newSession()
    }

    private companion object {
        const val K_COUNT = "session.count"
        const val K_START = "session.start"
        const val K_FIRST = "session.first_open"
    }
}
