package com.roviora.adkit.core

import com.roviora.adkit.AdFormat
import com.roviora.adkit.config.AdKitConfig

/** Google's official demo ad units for the Next-Gen SDK (developers.google.com/admob/android/next-gen/test-ads). */
internal object TestAdUnits {
    const val APP_ID = "ca-app-pub-3940256099942544~3347511713"
    const val APP_OPEN = "ca-app-pub-3940256099942544/9257395921"
    const val BANNER_ADAPTIVE = "ca-app-pub-3940256099942544/9214589741"
    const val BANNER_FIXED = "ca-app-pub-3940256099942544/6300978111"
    const val INTERSTITIAL = "ca-app-pub-3940256099942544/1033173712"
    const val REWARDED = "ca-app-pub-3940256099942544/5224354917"
    const val REWARDED_INTERSTITIAL = "ca-app-pub-3940256099942544/5354046379"
    const val NATIVE = "ca-app-pub-3940256099942544/2247696110"

    fun forFormat(format: AdFormat, fixedBanner: Boolean = false): String = when (format) {
        AdFormat.APP_OPEN -> APP_OPEN
        AdFormat.INTERSTITIAL -> INTERSTITIAL
        AdFormat.REWARDED -> REWARDED
        AdFormat.REWARDED_INTERSTITIAL -> REWARDED_INTERSTITIAL
        AdFormat.BANNER -> if (fixedBanner) BANNER_FIXED else BANNER_ADAPTIVE
        AdFormat.NATIVE -> NATIVE
    }
}

/**
 * Turns a unit key into the waterfall to request. In test mode (debuggable host or `test_mode`)
 * every request goes to Google's test unit for the format: real IDs are never requested (rule 5).
 */
internal class UnitResolver(
    private val optionUnits: Map<String, List<String>>,
    private val isDebuggable: Boolean,
) {
    fun isTestMode(config: AdKitConfig): Boolean = isDebuggable || config.testMode

    fun waterfall(unitKey: String, format: AdFormat, config: AdKitConfig, fixedBanner: Boolean = false): List<String> {
        if (isTestMode(config)) return listOf(TestAdUnits.forFormat(format, fixedBanner))
        return config.units[unitKey]?.takeIf { it.isNotEmpty() } ?: optionUnits[unitKey].orEmpty()
    }
}
