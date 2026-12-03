package com.roviora.adkit.demo

import android.app.Application
import com.roviora.adkit.AdKit
import com.roviora.adkit.AdKitOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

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
        // Collect events for the whole process, so nothing is missed while a screen is gone.
        CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
            AdKit.events.collect { DemoLog.add("event $it") }
        }
    }
}
