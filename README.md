# AdKit

Android ads library for Roviora Lab apps: Google Mobile Ads **Next-Gen SDK** + Meta Audience Network (bidding), driven by **Firebase Remote Config**. Kotlin, XML Views, no DI.

> Status: pre-1.0. Consent, config and the rules engine work; ad formats arrive in the next versions.

## Install (JitPack)

```kotlin
// settings.gradle.kts
dependencyResolutionManagement { repositories { google(); mavenCentral(); maven("https://jitpack.io") } }

// app/build.gradle.kts
dependencies { implementation("com.github.fenil-vavaiya:adkit:<tag>") }
```

AdKit already excludes the legacy `play-services-ads` / `play-services-ads-lite` modules on its own dependencies, as Google's Next-Gen mediation guide requires. If another library in your app pulls them in, add the same exclusion globally:

```kotlin
configurations.configureEach {
    exclude(group = "com.google.android.gms", module = "play-services-ads")
    exclude(group = "com.google.android.gms", module = "play-services-ads-lite")
}
```

## Set up

1. Manifest (UMP needs the app ID here too):
   ```xml
   <meta-data android:name="com.google.android.gms.ads.APPLICATION_ID" android:value="ca-app-pub-…~…" />
   ```
2. `res/raw/adkit_defaults.json`: your app's defaults (schema in `CONFIG.md`).
3. Firebase (optional): apply `com.google.gms.google-services` in your app and add the `adkit_config` parameter (JSON string). Without Firebase, AdKit runs on the local defaults.
4. `Application.onCreate()`:
   ```kotlin
   AdKit.init(this, AdKitOptions(
       admobAppId = "ca-app-pub-…~…",
       defaultsJson = R.raw.adkit_defaults,
       units = mapOf("interstitial_main" to listOf("ca-app-pub-…/high", "ca-app-pub-…/all")),
       logging = BuildConfig.DEBUG,
   ))
   ```
5. Splash: `AdKit.runSplash(this) { goHome() }`.

Debuggable builds always request Google's test ad units.

## API

```kotlin
AdKit.showInterstitial(activity, "pdf_saved") { continueFlow() }
AdKit.showRewarded(activity, "unlock_export", onReward = { grant() }) { continueFlow() }
AdKit.showRewardedInterstitial(activity, "bonus", onReward = { … }) { … }
AdKit.bindBanner(container, viewLifecycleOwner, "home_banner")
AdKit.bindNative(container, viewLifecycleOwner, "files_native", NativeTemplate.MEDIUM)
AdKit.setPremium(true)
AdKit.suppressNextAppOpen()
if (AdKit.isPrivacyOptionsRequired) AdKit.showPrivacyOptions(activity)
AdKit.placementExtra("files_native", "every_n_items", default = 8)
AdKit.events // SharedFlow<AdKitEvent>
```

Every completion callback fires exactly once, whether the ad shows or not. AdKit never throws into the host.

Full-screen formats (interstitial, rewarded, rewarded interstitial, app open) are preloaded per unit key through the waterfall you pass in `units` (first ID first), with backoff on failure and expiry (app open 4 h, others 1 h). If a placement triggers while its ad is still loading, AdKit shows a "Loading ad…" overlay for up to `load_timeout_ms`, then skips. App open shows on returns after `min_background_sec` and never over another full-screen ad, on an excluded screen, or after `suppressNextAppOpen()` (call it just before launching a picker, share sheet or billing flow).

APIs marked `@AdKitDebugApi` (config inspection, local override, simulator) are for the demo harness and debug tools and may change in any minor version.

## Demo harness

`:demo` is the test bench: **Config** (resolved config with the source of each value, force fetch, local override), **Simulator** (the rules engine on a fake clock), **Formats** (real Google test ads per placement, live unit-cache state, simulate no fill, 30 s expiry, photo-picker and excluded-screen app-open checks, splash demo; every callback is counted and logged to logcat tag `AdKitDemo`), **Debug**.
