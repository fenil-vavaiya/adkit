package com.roviora.adkit.core

import com.facebook.ads.AdSettings
import com.roviora.adkit.util.Logger

/**
 * Meta Audience Network settings that Google's adapter does not set for us. The adapter itself is
 * initialised by `MobileAds.initialize` (Google's Next-Gen Meta guide: "No additional code is
 * required"); these must be applied before that call so they reach Meta's bidding request.
 *
 * - Data processing options (Meta, "Data processing options for US users"): Limited Data Use with
 *   country/state 0/0 = Meta determines the user's location, so LDU applies only in the US states
 *   that require it. Off = explicitly not enabling LDU (empty options).
 * - Test mode: debuggable hosts or config `test_mode` → Meta test ads; plus the hashed test device
 *   IDs Meta prints in logcat ("AdSettings.addTestDevice(...)").
 *
 * Every call is guarded: a host that removed the Meta adapter keeps working.
 */
internal object MetaMediation {
    @Volatile private var lastTestMode: Boolean? = null
    @Volatile private var ldu: Boolean? = null

    fun applyPrivacy(limitedDataUse: Boolean) {
        if (ldu == limitedDataUse) return
        try {
            if (limitedDataUse) AdSettings.setDataProcessingOptions(arrayOf(LDU), GEO_AUTO, GEO_AUTO)
            else AdSettings.setDataProcessingOptions(arrayOf())
            ldu = limitedDataUse
            Logger.d("Meta data processing options: ${if (limitedDataUse) "LDU (location by Meta)" else "none"}")
        } catch (t: Throwable) {
            Logger.w("Meta data processing options not applied (Meta SDK missing?): ${t.javaClass.simpleName}")
        }
    }

    fun applyTestMode(testMode: Boolean, testDeviceHashes: List<String>) {
        if (lastTestMode == testMode) return
        try {
            AdSettings.setTestMode(testMode)
            if (testMode && testDeviceHashes.isNotEmpty()) AdSettings.addTestDevices(testDeviceHashes)
            if (!testMode) AdSettings.clearTestDevices()
            lastTestMode = testMode
            Logger.d("Meta test mode = $testMode (${testDeviceHashes.size} test device hashes)")
        } catch (t: Throwable) {
            Logger.w("Meta test mode not applied (Meta SDK missing?): ${t.javaClass.simpleName}")
        }
    }

    private const val LDU = "LDU"
    /** 0 / 0 = "request that we determine the location" (Meta's docs). */
    private const val GEO_AUTO = 0
}
