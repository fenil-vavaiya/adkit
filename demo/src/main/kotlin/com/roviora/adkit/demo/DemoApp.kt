package com.roviora.adkit.demo

import android.app.Application
import com.roviora.adkit.AdKit
import com.roviora.adkit.AdKitOptions

class DemoApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AdKit.init(
            this,
            AdKitOptions(
                admobAppId = getString(R.string.admob_app_id),
                defaultsJson = R.raw.adkit_defaults,
                // Debuggable builds always use Google's test units anyway (rule 5).
                units = mapOf(
                    "interstitial_main" to listOf("ca-app-pub-3940256099942544/1033173712"),
                    "rewarded_main" to listOf("ca-app-pub-3940256099942544/5224354917"),
                ),
                remoteConfigKey = "adkit_config",
                testDeviceIds = emptyList(),
                logging = BuildConfig.DEBUG,
            ),
        )
    }
}
