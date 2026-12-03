# CLAUDE.md — AdKit

You are building **AdKit**, a reusable Android ads library that every Roviora Lab app adds as one Gradle dependency from GitHub (via JitPack). AdKit wraps the **Google Mobile Ads (GMA) Next-Gen SDK** with **Meta Audience Network mediation**, and every switch, counter and cap is driven by **Firebase Remote Config**, so each app is tuned remotely without a Play Store update. Read this file, `CONFIG.md` and `PROGRESS.md` (create it if missing) at the start of every session. These rules outrank anything you infer.

---

## 0. Identity

| Key | Value |
|---|---|
| Library name | AdKit |
| GitHub repo | `fenil-vavaiya/adkit` (public) |
| Distribution | JitPack, from git tags (`1.0.0`, `1.1.0`…). Semantic versioning: a breaking public-API change = new major version. |
| Package | `com.roviora.adkit` (library) · `com.roviora.adkit.demo` (demo app) |
| Modules | `:adkit` — Android library, the only published artifact · `:demo` — Android app, the harness, **never published** |
| minSdk | 24 (Meta Audience Network adapter requires it; Roviora apps are 26+) |
| compileSdk / targetSdk | 37 (if not installed, use 36 and log it) |
| Language | Kotlin only. No Java files. |
| UI | **XML Views only.** No Jetpack Compose anywhere. |
| DI | **None inside the library.** One public `AdKit` object + plain Kotlin classes. Apps may wrap it in Hilt themselves. |
| Async | Kotlin coroutines + Flow |
| Toolchain | Same as the other Roviora projects (AGP 9.x with built-in Kotlin, KSP not needed). |

---

## 1. Build philosophy

- **No automated tests.** No JUnit, Espresso, Robolectric, MockK — not even the dependencies. No `test/` or `androidTest/` source sets.
- **What replaces tests: the demo app (`:demo`) is the harness.** Tabs:
  - **Config** — the resolved config, where each value came from (library default / app default / remote / local override), last fetch time, "Force fetch", and a JSON box to paste a local override.
  - **Simulator** — the rules engine with a fake clock: pick a placement, "Trigger", "Trigger ×100", "Next day", "New session", "Become new user", "Premium on/off" → a log of SHOW / SKIP(reason) per trigger. No real ads involved.
  - **Formats** — a button per format and placement, live cache state per unit key (empty / loading / ready / expired, age, which waterfall ID filled).
  - **Debug** — opens the library's own debug panel and the SDK's Ad Inspector.
  Every session adds to the harness. Verification is: build, open the demo, tap.
- Every session ends with **`./gradlew :adkit:assembleRelease :demo:assembleDebug lint :adkit:publishToMavenLocal`** passing with **zero errors**. Warnings are fine.
- No release ceremony beyond what a library needs: `jitpack.yml`, `maven-publish`, a short `CHANGELOG.md` (one line per version), `README.md`.

---

## 2. Hard rules

1. **AdKit must never crash or freeze the host app.** Every public entry point catches everything, logs it, and completes. Every ad SDK and Firebase call is guarded. A broken config, missing Firebase, no network, no fill, a destroyed Activity: all are normal outcomes, not crashes.
2. **The completion callback fires exactly once, always.** `showInterstitial(...) { onDone }`, rewarded, app open and `runSplash` call `onDone` exactly once — after the ad closes, or immediately when the ad is skipped for any reason, or on a timeout, or when the Activity dies. The host app's flow must never depend on an ad showing. Guard with an atomic "completed" flag.
3. **Consent first.** Google's User Messaging Platform (UMP) runs before any ad request. No ad request (not even a preload) until consent says ads may be requested. Expose the privacy-options entry point for the host's Settings screen.
4. **GMA Next-Gen SDK only.** Artifact `com.google.android.libraries.ads.mobile.sdk:ads-mobile-sdk` (latest stable 1.x). No imports from the legacy `com.google.android.gms.ads` packages anywhere. Exclude the legacy `play-services-ads` / `play-services-ads-lite` modules exactly as Google's Next-Gen Meta mediation guide shows, declared on AdKit's own dependencies so host apps inherit the exclusions. **Before writing each format, fetch and follow the current official Next-Gen docs for it** (developers.google.com/admob/android/next-gen/…); do not code from memory of the legacy SDK.
5. **Test ads in debuggable builds, always.** When the host app is debuggable (`ApplicationInfo.FLAG_DEBUGGABLE`) or config `test_mode` is true, AdKit uses Google's official test ad unit IDs and registers test devices. Real ad unit IDs are never requested from a debug build.
6. **One full-screen ad at a time.** Interstitial, rewarded, rewarded interstitial and app open share one "full-screen showing" lock. Show only on a resumed, non-finishing Activity.
7. **Config is data, never trusted blindly.** Remote JSON is parsed on a background thread, validated, merged key by key over the app's defaults; invalid JSON or invalid values are rejected (keep the last good config), logged and reported as an analytics event. Unknown keys are ignored. Details in CONFIG.md §1.
8. **Firebase is optional at runtime.** If the host has no Firebase (`FirebaseApp` not initialised), AdKit runs on the app's local defaults and the last good config — no crash. The library never applies the `google-services` plugin; each host app does.
9. **No leaks.** AdKit is an Application-scoped singleton. Activities are held weakly. Banner and native views are tied to a `LifecycleOwner` and destroyed in `onDestroy`. Loaded full-screen ads are released when premium turns on.
10. **Never block the main thread.** SDK initialisation, config parsing, disk I/O for counters (SharedPreferences `apply()` only) all happen off the main thread or asynchronously.
11. **Small, deliberate public API.** Kotlin `explicitApi()` mode. Public types live in `com.roviora.adkit` (the `AdKit` object, options, enums, listeners, views); everything else is `internal`.
12. **No resource clashes with host apps.** `resourcePrefix = "adkit_"` in the library's Gradle; every resource, style, attr and string uses it.
13. **No hardcoded strings or colours in layouts or code.** Library strings (loading overlay, "Ad" badge, debug panel) in `res/values` with **en, hi, gu** translations. Native templates take colours from host-theme attrs with sensible fallbacks.
14. **Ship consumer ProGuard/R8 rules** (`consumer-rules.pro`) so host apps with minify on keep working.
15. **Policy guardrails are not configurable** (CONFIG.md §7): Remote Config can turn ads down or off, never past these limits.

---

## 3. Libraries (all free, no paid keys)

| Need | Library |
|---|---|
| Ads | GMA Next-Gen SDK `com.google.android.libraries.ads.mobile.sdk:ads-mobile-sdk` (latest stable 1.x) |
| Consent | Google UMP (comes with the Next-Gen SDK; add it explicitly only if the docs say so) |
| Mediation | Meta Audience Network adapter `com.google.ads.mediation:facebook` (latest), bidding; with the legacy-SDK exclusions from Google's guide |
| Remote config + analytics | Firebase BoM → `firebase-config`, `firebase-analytics` |
| Lifecycle | `androidx.lifecycle:lifecycle-process` (ProcessLifecycleOwner for app open), `lifecycle-runtime-ktx` |
| UI | AppCompat, Material, RecyclerView (debug panel only), ConstraintLayout |
| Async | kotlinx-coroutines-android |
| Demo only (`debugImplementation` of `:demo`) | LeakCanary |

If any artifact fails to resolve, try the previous stable version once, then log it in PROGRESS.md under "Decisions made autonomously". Do not stall.

---

## 4. Public API (target shape — sessions must converge on this)

```kotlin
// Application.onCreate()
AdKit.init(
    application,
    AdKitOptions(
        admobAppId = "...",                       // as required by the Next-Gen init docs
        defaultsJson = R.raw.adkit_defaults,       // the app's local defaults (CONFIG.md schema)
        units = mapOf(                             // unit key → waterfall of ad unit IDs (high → all prices)
            "interstitial_main" to listOf("ca-app-pub-…/high", "ca-app-pub-…/all"),
        ),
        remoteConfigKey = "adkit_config",
        testDeviceIds = listOf(),
        logging = BuildConfig.DEBUG,
    )
)

AdKit.runSplash(activity) { goHome() }              // consent → config (bounded) → optional cold-start app open → onDone
AdKit.showInterstitial(activity, "pdf_saved") { continueFlow() }
AdKit.isRewardedReady("unlock_export")
AdKit.showRewarded(activity, "unlock_export", onReward = { grant() }) { continueFlow() }
AdKit.showRewardedInterstitial(activity, "bonus", onReward = { … }) { … }
AdKit.bindBanner(container, lifecycleOwner, "home_banner")
AdKit.bindNative(container, lifecycleOwner, "list_native", template = NativeTemplate.MEDIUM) // or a custom layout
AdKit.setPremium(true)                              // tears everything down, hides banners/natives
AdKit.suppressNextAppOpen()                         // call before launching pickers, share sheets, billing
AdKit.isPrivacyOptionsRequired / AdKit.showPrivacyOptions(activity)
AdKit.placementExtra("list_native", "every_n_items", default = 8)
AdKit.events: SharedFlow<AdKitEvent>                // for the host's own analytics/UI
AdKit.openDebugPanel(activity)                      // debuggable hosts, or config debug_panel = true
```

---

## 5. Project structure

```
adkit/  (repo root: CLAUDE.md, CONFIG.md, PROMPTS.md, PROGRESS.md, README.md, CHANGELOG.md, jitpack.yml)
├── adkit/src/main/kotlin/com/roviora/adkit/
│   ├── AdKit.kt                 public facade
│   ├── (public types)           AdKitOptions, AdFormat, SkipReason, AdKitEvent, NativeTemplate, AdKitBannerView…
│   ├── config/                  defaults loader, JSON parser + validator, merger, LastGoodStore, RemoteConfigSource (+ real-time)
│   ├── rules/                   Gatekeeper, SessionTracker, CounterStore, CapStore, Clock (fakeable for the simulator)
│   ├── consent/                 ConsentManager (UMP)
│   ├── core/                    SdkInitializer, UnitCache, WaterfallLoader (retry/backoff), ExpiryPolicy, FullscreenLock
│   ├── formats/                 interstitial/, rewarded/, rewardedinterstitial/, appopen/ (AppOpenManager), banner/, nativead/
│   ├── analytics/               AdKitAnalytics (Firebase), event names, revenue
│   ├── ui/                      LoadingOverlay, DebugPanelActivity
│   └── util/                    Logger, lifecycle helpers, CompletionGuard
└── demo/                        harness app (Config · Simulator · Formats · Debug)
```

---

## 6. Working style

- Plan briefly, then build. Don't ask me questions mid-session; make the reasonable call and log it in `PROGRESS.md` → "Decisions made autonomously".
- Prefer finishing a smaller feature properly over half-building a bigger one. Unfinished work goes in `PROGRESS.md` → "Carried over".
- If an error resists 3 attempts, revert that change, leave `// TODO(adkit): <why>`, log it, move on. Never leave the tree not compiling.
- Commit at the end of each session (or phase) with `Session N: <title>`.
- End every session with a report: what shipped, decisions, carried over, and a **"Test on device"** checklist of exact taps in the demo app.
