# AdKit

Android ads library for Roviora Lab apps: Google Mobile Ads **Next-Gen SDK** + Meta Audience Network (bidding), driven by **Firebase Remote Config**. Kotlin, XML Views, no DI.

> Status: pre-1.0. Consent, config, rules engine, all full-screen formats, banner, native, revenue analytics and the debug panel work.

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

## Banners

```kotlin
AdKit.bindBanner(container, viewLifecycleOwner, "home_banner")   // container: an empty FrameLayout
```
or in XML (binds itself to the view tree's LifecycleOwner):
```xml
<com.roviora.adkit.AdKitBannerView
    android:layout_width="match_parent" android:layout_height="wrap_content"
    app:adkit_placement="home_banner" />
```
Size (`adaptive_anchored`, `banner_320x50`, `medium_rectangle`), `collapsible` (`off`/`top`/`bottom`) and `reserve_space` come from the placement config. The container collapses to nothing on no fill, ads off or premium; it reacts live to config and `setPremium`. Meta does not bid on adaptive banners: use a fixed size where Meta banner demand matters.

## Natives

```kotlin
AdKit.bindNative(container, viewLifecycleOwner, "files_native", NativeTemplate.MEDIUM)
AdKit.bindNative(container, viewLifecycleOwner, "files_native", customLayout = R.layout.my_native)
```

**Custom layout contract**: the root is a `com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdView`, or contains one with id `@id/adkit_native_ad_view`. Views by id (all optional except the headline; missing assets are hidden):

| id | view | asset |
|---|---|---|
| `adkit_native_headline` | TextView (required) | headline |
| `adkit_native_body` | TextView | body |
| `adkit_native_cta` | Button / TextView | call to action |
| `adkit_native_icon` | ImageView | icon |
| `adkit_native_media` | `…sdk.nativead.MediaView` | media (Meta native needs it) |
| `adkit_native_advertiser` | TextView | advertiser or store |
| `adkit_native_star_rating` | RatingBar | star rating |
| `adkit_native_badge` | TextView | your "Ad" label (left as is) |

Templates take colours from your theme: `adkit_nativeBackground`, `adkit_nativeTextPrimary`, `adkit_nativeTextSecondary`, `adkit_nativeCtaBackground`, `adkit_nativeCtaText`, `adkit_nativeBadgeBackground`, `adkit_nativeBadgeText`; else Material `colorSurface` / `colorOnSurface` / `colorOnSurfaceVariant` / `colorPrimary` / `colorOnPrimary`; else neutral fallbacks. Config `template` can name `small`, `medium` or a key of `AdKitOptions.nativeLayouts`.

Lists: ads every `extras.every_n_items` items.
```kotlin
val ads = AdKitNativeList("list_native")
override fun getItemCount() = ads.totalCount(items.size)
override fun getItemViewType(p: Int) = if (ads.isAdPosition(p)) AD else ITEM
// ITEM: items[ads.contentPosition(p)] · AD: ads.bind(holder.container, lifecycleOwner)
```
Natives are pooled per unit (`pool_size`).

## Analytics and Meta

With Firebase Analytics present, AdKit logs `adkit_show`, `adkit_click`, `adkit_skip`, `adkit_config_error` and `ad_impression` (value, currency, ad source) at `analytics.level = basic`, plus request/load/fail at `verbose`. Don't also link AdMob's automatic `ad_impression`, or revenue counts twice.

Meta: AdKit sets Limited Data Use (US state privacy) before mediation starts; turn it off with `AdKitOptions(metaLimitedDataUse = false)`. Meta test mode is on whenever AdKit uses test ads; add device hashes from logcat with `metaTestDeviceHashes`.

## Debug panel

`AdKit.openDebugPanel(activity)` (debuggable builds, or config `debug_panel = true`): status, counters/caps/cooldowns with "Reset counters", ad caches, last 50 events and errors, resolved config with sources, "Force fetch config", "Open Ad Inspector".

## Demo harness

`:demo` is the test bench: **Config** (resolved config with the source of each value, force fetch, local override), **Simulator** (the rules engine on a fake clock), **Formats** (real Google test ads per placement, live unit-cache state, simulate no fill, 30 s expiry, photo-picker and excluded-screen app-open checks, splash demo; every callback is counted and logged to logcat tag `AdKitDemo`), **Debug** (debug panel, Ad Inspector), plus Banner and Native screens.
