# AdKit

AdKit is the ads library every Roviora Lab Android app adds as one Gradle dependency. It wraps the **Google Mobile Ads Next-Gen SDK** with **Meta Audience Network** bidding, and every switch, counter and cap comes from **Firebase Remote Config**, so each app is tuned remotely without a Play Store update.

- All formats: app open, interstitial, rewarded, rewarded interstitial, banner (adaptive, fixed, MREC, collapsible), native (templates or your own layout, pools, list helper).
- Consent first (Google UMP); test ads in every debuggable build; one full-screen ad at a time.
- A rules engine: new-user grace, trigger counters, cooldowns, per-session and per-day caps, app-open guards.
- Waterfalls per unit (high floor → all prices), backoff, expiry, preloading.
- Firebase Analytics events, including `ad_impression` with revenue. Firebase is optional.
- Never crashes or blocks the host: every completion callback fires exactly once.

Kotlin, XML Views, no DI. minSdk 24.

## Integration in 10 steps

1. **JitPack repository**, in `settings.gradle.kts`:
   ```kotlin
   dependencyResolutionManagement {
       repositories { google(); mavenCentral(); maven("https://jitpack.io") }
   }
   ```
2. **Dependency**, in `app/build.gradle.kts`:
   ```kotlin
   dependencies { implementation("com.github.fenil-vavaiya:adkit:1.0.0") }
   ```
   This is the coordinate JitPack's build log reports for tag `1.0.0`, confirmed by a fresh app resolving it from JitPack and initialising AdKit.
   AdKit already excludes the legacy `play-services-ads` / `play-services-ads-lite` modules, as Google's Next-Gen mediation guide requires. If another library pulls them in, exclude them app-wide:
   ```kotlin
   configurations.configureEach {
       exclude(group = "com.google.android.gms", module = "play-services-ads")
       exclude(group = "com.google.android.gms", module = "play-services-ads-lite")
   }
   ```
3. **Firebase** (optional, recommended): create one Firebase project per app, add `google-services.json`, and apply `com.google.gms.google-services` in the app module (AdKit never applies it). Without Firebase, AdKit runs on the app's local defaults.
4. **AdMob app ID** in the app manifest (UMP reads it from there):
   ```xml
   <meta-data android:name="com.google.android.gms.ads.APPLICATION_ID" android:value="ca-app-pub-…~…" />
   ```
5. **`AdKit.init`** in `Application.onCreate()`:
   ```kotlin
   AdKit.init(this, AdKitOptions(
       admobAppId = "ca-app-pub-…~…",
       defaultsJson = R.raw.adkit_defaults,
       units = mapOf(
           "interstitial_main" to listOf("ca-app-pub-…/high", "ca-app-pub-…/all"),
           "banner_main" to listOf("ca-app-pub-…/all"),
       ),
       logging = BuildConfig.DEBUG,
   ))
   ```
6. **`runSplash`** on your splash screen: consent, then config (bounded), then an optional cold-start app open:
   ```kotlin
   AdKit.runSplash(this) { goHome() }
   ```
7. **Placements** where ads belong:
   ```kotlin
   AdKit.showInterstitial(activity, "pdf_saved") { continueFlow() }
   AdKit.showRewarded(activity, "unlock_export", onReward = { grant() }) { continueFlow() }
   AdKit.bindBanner(container, viewLifecycleOwner, "home_banner")
   AdKit.bindNative(container, viewLifecycleOwner, "files_native")
   ```
8. **Defaults JSON** in `res/raw/adkit_defaults.json`: your placements, units and rules (schema in [CONFIG.md](CONFIG.md); a full example is [remote-config-template.json](remote-config-template.json)). Put the same JSON, tuned, in the Remote Config parameter `adkit_config`.
9. **Privacy options in Settings**:
   ```kotlin
   privacyRow.isVisible = AdKit.isPrivacyOptionsRequired
   privacyRow.setOnClickListener { AdKit.showPrivacyOptions(activity) }
   ```
10. **`suppressNextAppOpen()` before pickers, share sheets and billing**, so returning from them doesn't show an app open ad:
    ```kotlin
    AdKit.suppressNextAppOpen(); pickPhoto.launch(request)
    ```

Debuggable builds always request Google's test ad units (and run Meta in test mode), whatever IDs you pass.

## Public API

Everything is on the `AdKit` object. Every method is safe to call at any time (before `init`, offline, with a dying Activity). None throws into the host, and every completion callback fires exactly once, on the main thread.

### Setup and consent
| Member | |
|---|---|
| `init(application, options: AdKitOptions)` | Once, in `Application.onCreate()`. Later calls are ignored. |
| `isInitialized: Boolean` | |
| `runSplash(activity, onDone)` | Consent → config (bounded by `app_open.cold_start_timeout_ms`) → cold-start app open → `onDone`. |
| `canRequestAds: Boolean` | Consent allows ad requests. |
| `isPrivacyOptionsRequired: Boolean` | Show a "Privacy settings" entry when true. |
| `showPrivacyOptions(activity, onDismissed = {})` | Google's privacy options form. |

### Full-screen
| Member | |
|---|---|
| `showInterstitial(activity, placement, onDone)` | Shows if the rules allow, else skips. `onDone` after close or immediately on skip. |
| `showRewarded(activity, placement, onReward, onDone)` | User-chosen. `onReward` at most once; also when no ad can show and `reward_if_unavailable` is true. |
| `showRewardedInterstitial(activity, placement, onReward, onDone)` | Rules like an interstitial; rewards only when watched. |
| `isRewardedReady(placement): Boolean` | A rewarded ad is loaded (also starts a lazy load). |
| `suppressNextAppOpen()` | The next return to the app shows no app open ad. |

### Banners and natives
| Member | |
|---|---|
| `bindBanner(container: ViewGroup, lifecycleOwner, placement)` | Loads into an empty `FrameLayout`, follows the lifecycle, reacts live to config / premium / consent. |
| `bindNative(container, lifecycleOwner, placement, template = NativeTemplate.MEDIUM, @LayoutRes customLayout = 0)` | Template `SMALL` / `MEDIUM`, or your layout. |
| `unbind(container)` | Destroy now (normally automatic in `onDestroy`). |
| `isInlineEnabled(placement): Boolean` | Banners/natives for this placement may show now. |
| `AdKitBannerView` | XML view: `app:adkit_placement="home_banner"`; binds to the view tree's LifecycleOwner. `placement` is settable. |
| `AdKitNativeList(placement, defaultEveryN = 8)` | RecyclerView helper: `everyN`, `enabled`, `adCount(n)`, `totalCount(n)`, `isAdPosition(pos)`, `contentPosition(pos)`, `bind(container, owner, template = SMALL, customLayout = 0)`. |

### Premium, extras, events
| Member | |
|---|---|
| `setPremium(Boolean)`, `isPremium` | Persisted. On: releases loaded ads, hides banners/natives (an ad on screen stays until closed). |
| `placementExtra(placement, key, default)` | Int / Long / Double / Boolean / String overloads, from the placement's `extras`. |
| `events: SharedFlow<AdKitEvent>` | `ConfigApplied`, `ConfigError`, `ConsentUpdated`, `SdkInitialized`, `LoadStarted`, `Loaded`, `LoadFailed`, `Expired`, `Skipped(reason: SkipReason)`, `Shown`, `Impression`, `Paid(valueMicros, currencyCode, precision, adSource)`, `ShowFailed`, `Clicked`, `Dismissed`, `Rewarded`, `PremiumChanged`. |
| `openDebugPanel(activity)` | Debuggable builds, or config `debug_panel = true`. |

`SkipReason`: `CONSENT`, `DISABLED`, `PREMIUM`, `GRACE`, `COUNTER`, `COOLDOWN`, `CAP`, `BUSY`, `NOT_READY`.

### `AdKitOptions`
| Parameter | Default | |
|---|---|---|
| `admobAppId` | — | Also in the manifest (step 4). |
| `defaultsJson` | `0` | Raw resource with the app's defaults. |
| `units` | `{}` | Unit key → waterfall of ad unit IDs, highest floor first. Remote `units` override it. |
| `remoteConfigKey` | `"adkit_config"` | |
| `testDeviceIds` | `[]` | Google test devices (also UMP test devices). |
| `logging` | `false` | Logcat tag `AdKit`. |
| `minFetchIntervalSeconds` | `null` | `null` = 1 h in release, 0 when debuggable. |
| `metaTestDeviceHashes` | `[]` | Meta test devices (Meta logs the hash in logcat). |
| `metaLimitedDataUse` | `true` | Meta Limited Data Use for US state privacy laws (Meta geolocates). |
| `nativeLayouts` | `{}` | Name → layout, for config `template` values naming your own layouts. |

APIs marked `@AdKitDebugApi` (config inspection, local override, consent debugging, simulator, cache state, Ad Inspector) are for the demo harness and debug tools and may change in any minor version.

## Banners

```kotlin
AdKit.bindBanner(container, viewLifecycleOwner, "home_banner")   // container: an empty FrameLayout
```
or in XML:
```xml
<com.roviora.adkit.AdKitBannerView
    android:layout_width="match_parent" android:layout_height="wrap_content"
    app:adkit_placement="home_banner" />
```
Size (`adaptive_anchored`, `banner_320x50`, `medium_rectangle`), `collapsible` (`off` / `top` / `bottom`) and `reserve_space` come from the placement config. The container collapses to nothing on no fill, ads off, premium or withdrawn consent. Meta does not bid on adaptive banners, so use a fixed size where Meta banner demand matters.

## Natives

```kotlin
AdKit.bindNative(container, viewLifecycleOwner, "files_native", NativeTemplate.MEDIUM)
AdKit.bindNative(container, viewLifecycleOwner, "files_native", customLayout = R.layout.my_native)
```

### Native view-ID contract (custom layouts)

The root is a `com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdView`, or contains one with the id `@id/adkit_native_ad_view`. AdKit finds these ids inside it. All are optional except the headline; views for missing assets are hidden.

| id | View | Asset |
|---|---|---|
| `adkit_native_headline` | TextView (**required**) | headline |
| `adkit_native_body` | TextView | body |
| `adkit_native_cta` | Button / TextView | call to action |
| `adkit_native_icon` | ImageView | icon |
| `adkit_native_media` | `…sdk.nativead.MediaView` | media (Meta native requires it) |
| `adkit_native_advertiser` | TextView | advertiser, else store |
| `adkit_native_star_rating` | RatingBar | star rating |
| `adkit_native_badge` | TextView | your "Ad" label (left as is; policy requires one) |

The SDK adds the AdChoices icon (top right). Register named layouts with `AdKitOptions.nativeLayouts` to switch them from config (`"template": "<name>"`).

### Template colours

The `small` and `medium` templates read these theme attributes, falling back to the Material ones and then to neutral colours:

| AdKit attr | Fallback |
|---|---|
| `adkit_nativeBackground` | `colorSurface` |
| `adkit_nativeTextPrimary` | `colorOnSurface` |
| `adkit_nativeTextSecondary` | `colorOnSurfaceVariant` |
| `adkit_nativeCtaBackground` | `colorPrimary` |
| `adkit_nativeCtaText` | `colorOnPrimary` |
| `adkit_nativeBadgeBackground` / `adkit_nativeBadgeText` | AdKit's badge colours |

### Lists

An ad every `extras.every_n_items` items:
```kotlin
val ads = AdKitNativeList("list_native")
override fun getItemCount() = ads.totalCount(items.size)
override fun getItemViewType(p: Int) = if (ads.isAdPosition(p)) AD else ITEM
// ITEM: items[ads.contentPosition(p)]   AD: ads.bind(holder.container, lifecycleOwner)
```
Natives are pooled per unit (`pool_size`).

## Analytics

With Firebase Analytics present, AdKit logs `adkit_show`, `adkit_click`, `adkit_skip`, `adkit_config_error` and `ad_impression` (value, currency, ad source) at `analytics.level = basic`. At `verbose` it adds request, loaded and failed events (CONFIG.md §6). Don't also link AdMob's automatic `ad_impression`, or revenue counts twice.

## Meta Audience Network setup checklist

AdKit ships the Meta adapter (bidding) and sets Meta's Limited Data Use and test mode. Per app, you still need to:

1. **Meta Business account** → Meta Monetization Manager: create a property for the app, then a placement per format you mediate (interstitial, rewarded, banner 320×50 / MREC, native; use a **Native Banner** placement for natives shown in the `small` template, which has no MediaView).
2. **app-ads.txt**: add Meta's line (from Monetization Manager) next to AdMob's on your developer website.
3. **AdMob → Mediation → mediation group** per ad unit format: add Meta Audience Network as a **bidding** source with the Meta placement IDs. Meta does not bid on adaptive banners.
4. Check **AdMob → Privacy & messaging**: the GDPR message lists Meta as an ad partner.
5. Verify with **Ad Inspector** on a test device (debug panel → "Open Ad Inspector"): the mediation chain shows Meta, and a single-source test against Meta fills.

## Release checklist for host apps

- [ ] Real ad unit IDs from AdMob in `AdKitOptions.units` (or remote `units`), and the real AdMob app ID in `admobAppId` and the manifest. Never in a debuggable build, which always uses test units anyway.
- [ ] `app-ads.txt` on the developer website listed in Play Console, with AdMob's and Meta's lines.
- [ ] Play Console → App content: **Contains ads = Yes**; **Data safety** updated for the Google Mobile Ads SDK, Meta Audience Network and Firebase (device identifiers, app interactions, diagnostics, shared for advertising).
- [ ] AdMob privacy messages (GDPR, US states) published; the Settings screen shows privacy options when `isPrivacyOptionsRequired`.
- [ ] `adkit_config` set in the app's Firebase project (start from `remote-config-template.json`, replace placements with yours, keep `test_mode: false`).
- [ ] `suppressNextAppOpen()` before every picker, share sheet and billing flow; splash and purchase screens in `app_open.excluded_screens`.
- [ ] Release build with minify on: AdKit's consumer rules are applied automatically; smoke-test every placement once.

## Debug panel and demo

`AdKit.openDebugPanel(activity)` (debuggable builds, or config `debug_panel = true`) shows:
- status;
- counters, caps and cooldowns per placement, with "Reset counters";
- ad caches;
- the last 50 events and errors;
- the resolved config with the source of each value.

It also has "Force fetch config" and "Open Ad Inspector".

`:demo` is the test harness. Its tabs:
- **Config:** resolved config with sources, force fetch, local override, consent debugging.
- **Simulator:** the rules engine on a fake clock.
- **Formats:** real Google test ads per placement, live cache state, simulate no fill, short expiry, rapid triggers, premium mid-ad, app-open checks, and Banner and Native screens.
- **Debug:** debug panel, Ad Inspector, premium.

## Versions

AdKit follows semantic versioning; see [CHANGELOG.md](CHANGELOG.md). Built on GMA Next-Gen SDK 1.7.0, Meta adapter 6.22.1.0 and Firebase BoM 34.19.0.
