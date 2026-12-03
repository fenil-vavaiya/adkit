package com.roviora.adkit.core

import com.roviora.adkit.AdFormat

/** CONFIG.md §5: app open ads expire after 4 h, other full-screen ads after 1 h. */
internal class ExpiryPolicy {
    /** Debug only: one max age for every format (demo "short expiry"). */
    @Volatile
    var debugOverrideMs: Long? = null

    fun maxAgeMs(format: AdFormat): Long = debugOverrideMs ?: when (format) {
        AdFormat.APP_OPEN -> 4 * HOUR
        else -> HOUR
    }

    private companion object {
        const val HOUR = 60 * 60 * 1000L
    }
}
