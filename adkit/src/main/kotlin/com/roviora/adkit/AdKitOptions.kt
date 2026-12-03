package com.roviora.adkit

import androidx.annotation.RawRes

/**
 * Everything AdKit needs from the host at [AdKit.init].
 *
 * @param admobAppId the AdMob app ID (`ca-app-pub-…~…`). Also declare it in the host manifest as
 *   `com.google.android.gms.ads.APPLICATION_ID` meta-data (required by UMP, see README).
 * @param defaultsJson raw resource with the app's defaults (CONFIG.md schema), e.g. `R.raw.adkit_defaults`.
 * @param units unit key → waterfall of ad unit IDs, highest floor first. Remote `units` override these.
 * @param remoteConfigKey the Firebase Remote Config parameter holding the JSON config.
 * @param testDeviceIds ad test device IDs (also used as UMP hashed test device IDs).
 * @param logging logcat output under the tag `AdKit`.
 * @param minFetchIntervalSeconds Remote Config minimum fetch interval; null = 3600 in release, 0 when debuggable.
 * @param metaTestDeviceHashes Meta Audience Network hashed test device IDs (Meta logs the value to
 *   use in logcat). Used only while AdKit is in test mode.
 * @param metaLimitedDataUse Meta "Limited Data Use" for US state privacy laws, with the location
 *   determined by Meta (it applies only to users in the states that require it). Default on.
 * @param nativeLayouts layout name → layout resource, for placements whose config `template` names
 *   your own native layout (see README, "Native view-ID contract").
 */
public class AdKitOptions(
    public val admobAppId: String,
    @param:RawRes public val defaultsJson: Int = 0,
    public val units: Map<String, List<String>> = emptyMap(),
    public val remoteConfigKey: String = "adkit_config",
    public val testDeviceIds: List<String> = emptyList(),
    public val logging: Boolean = false,
    public val minFetchIntervalSeconds: Long? = null,
    public val metaTestDeviceHashes: List<String> = emptyList(),
    public val metaLimitedDataUse: Boolean = true,
    public val nativeLayouts: Map<String, Int> = emptyMap(),
)
