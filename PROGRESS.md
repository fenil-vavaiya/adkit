# PROGRESS — AdKit

## Session log
| Session | Title | Status |
|---|---|---|
| 1 | Foundation: project, config engine, consent, rules engine, harness | ✅ done (2026-12-03) |
| 2 | Full-screen formats: cache, waterfall, interstitial, rewarded, RI, app open, splash | ✅ done (2026-12-03) |

## Session 1 — what exists
- Modules `:adkit` (library, published) and `:demo` (harness, never published). Version catalog, `explicitApi()`, `resourcePrefix = "adkit_"`, `consumer-rules.pro`, no test components (disabled via the AGP variant API).
- Dependencies (all on `:adkit`): GMA Next-Gen `ads-mobile-sdk` 1.7.0, Meta adapter `com.google.ads.mediation:facebook` 6.22.1.0 with `play-services-ads` / `-lite` excluded on the dependency (published in POM + `.module`, so hosts inherit it), Firebase BoM 34.19.0 (config + analytics), lifecycle 2.11.1, coroutines 1.11.0, AppCompat/Material/RecyclerView/ConstraintLayout.
- Publishing: `maven-publish`, `com.github.fenil-vavaiya:adkit`, release component + sources jar, `jitpack.yml`.
- `util/` Logger, CompletionGuard, lifecycle helpers (ActivityTracker, onDestroyed, runOnMain), Clock (system + fake).
- `config/` typed schema + library defaults, org.json validator (per-value rejection, unknown keys ignored, unparseable → whole payload rejected), deep merge with per-key source, LastGoodStore, RemoteConfigSource (bounded fetchAndActivate, real-time listener, no-op without FirebaseApp), ConfigManager exposing a StateFlow.
- `consent/` ConsentManager over UMP (gather once per launch, form only when required, privacy options, debug geography, reset).
- `core/` SdkInitializer (background thread, after consent), TestAdUnits + UnitResolver (test IDs in debuggable/test_mode), FullscreenLock, AdKitEngine.
- `rules/` SessionTracker, CounterStore, CapStore, Gatekeeper (CONFIG.md §4 + app-open chain), Prefs/Memory stores.
- Public `AdKit` facade with the full §4 API shape; full-screen methods run the real Gatekeeper and complete with the skip reason (no ads yet); banner/native bind only hides when ads are off.
- Demo: Splash (runSplash) · Config · Simulator · Formats (real API + `AdKit.events` log) · Debug.

## Session 2 — what exists
- `core/` FullscreenFormat (one adapter per format over the Next-Gen `X.load(AdRequest, AdLoadCallback)` / `adEventCallback` / `show(activity[, reward])` APIs), WaterfallLoader (IDs in order, 60 s per request, on IO), UnitCache (one slot per unit key: READY / LOADING / BACKOFF / FAILED / EXPIRED / BLOCKED / EMPTY, exponential backoff `retry.base_ms·2^(n-1)` capped, `max_attempts` then waits for a trigger or new session, expiry timer, reload after show), ExpiryPolicy (app open 4 h, others 1 h, debug override).
- `formats/` interstitial / rewarded / rewardedinterstitial / appopen adapters; FullscreenPresenter (gate → optional wait with LoadingOverlay → FullscreenLock → show → exactly-once `onDone`; wait aborts on timeout, background, Activity destroyed); AppOpenManager (ProcessLifecycleOwner returns + resumed Activity; cold start in `runSplash`).
- `ui/LoadingOverlay` (decorView overlay, scrim + progress + `adkit_loading_ad`, en/hi/gu).
- Engine: preloads refresh on SDK ready, config change, consent change, new session, premium off; blocked loads (consent, ads off, premium, format off, no enabled placement, daily cap) clear the cache. `setPremium(true)` destroys every loaded ad.
- Public: `isRewardedReady`, `suppressNextAppOpen`; debug `unitCacheInfo`, `setSimulateNoFill`, `setDebugExpirySeconds`.
- Demo Formats tab: per-placement buttons, live cache list, suppress / photo picker (with and without suppression), splash demo, excluded screen, show-then-finish, simulate no fill, 30 s expiry; call counters (`call #n onDone ×k`, "‼ FIRED MORE THAN ONCE") mirrored to logcat `AdKitDemo`. Config tab: "Preset: formats".

## Decisions made autonomously
1. **Firebase BoM 34.19.0, not 35.2.0.** BoM 35.x (analytics 24.0.0) ships Kotlin 2.4 metadata; AGP 9.3.3's built-in Kotlin 2.2 can't read it. Fell back to the previous stable line once, per CLAUDE.md §3. Revisit when AGP bundles Kotlin ≥ 2.3/2.4.
2. **UMP not declared explicitly**: it is a transitive dependency of `ads-mobile-sdk` 1.7.0 (UMP 4.0.0), and the Next-Gen privacy docs do not say to add it.
3. **Request configuration only through `InitializationConfig.setRequestConfiguration`.** In Next-Gen, `MobileAds.setRequestConfiguration` before `initialize` throws (found on the emulator).
4. **Meta adapter: no init code.** Google's Next-Gen Meta guide: "No additional code is required"; `MobileAds.initialize` initialises adapters. With Google's sample app ID the adapter map lists the sample's networks, not Meta — expected.
5. **App ID in two places**: `AdKitOptions.admobAppId` (passed to `InitializationConfig` and to UMP via `ConsentRequestParameters.setAdMobAppId`) and the host manifest meta-data `com.google.android.gms.ads.APPLICATION_ID` (UMP needs it; documented in README).
6. **Harness APIs are public but opt-in** (`@AdKitDebugApi`: `configInfo`, `consentInfo`, overrides, `createSimulator`, consent debug, Ad Inspector) because `:demo` cannot see `internal`.
7. `kotlinx-coroutines-android` and `lifecycle-runtime-ktx` are `api` (Flow/StateFlow/LifecycleOwner are in the public API).
8. **runSplash budget** = `app_open.cold_start_timeout_ms`, shared by the consent-info update and the config wait. The consent *form* is not time-bounded (the user is interacting with it).
9. If the host never calls `runSplash`, consent is gathered on the first resumed Activity.
10. **after_show**: after a shown ad the count restarts at 0 and the next ad is on every `show_every`-th trigger; `start_after` delays only the first ad. (Restarting at 0 *and* re-applying `start_after` would give "every 2nd" for 1/3, contradicting CONFIG.md's "every 3rd trigger after the last ad".)
11. **Simulator**: starts as a new user (session 1); "Next day" jumps to 09:00 tomorrow *and* starts a new session; the simulated ad closes immediately on SHOW. Busy/resumed are always OK; "Ad ready" and "Consent OK" are switches.
12. **App-open skip reasons** (no dedicated enum values): excluded screen / suppressed / on_resume off → `DISABLED`; too short in background / cooldowns → `COOLDOWN`.
13. **Rewarded**: when skipped for any reason and `reward_if_unavailable` (default true, also for unknown placements), `onReward` fires once before `onDone`.
14. Remote parameter absent after a successful fetch → remote layer dropped and last good cleared (falls back to app defaults). Partially invalid remote → valid keys applied, `adkit_config_error` sent.
15. Global full-screen cooldown counts from the last *show* (not close); app open's `skip_after_fullscreen_sec` counts from the last *close*.
16. `WAKE_LOCK` declared in the library manifest (lint `MissingPermission` for FirebaseAnalytics; Firebase merges it anyway).
17. Version = env `VERSION` (set by JitPack from the tag), else `1.0.0-SNAPSHOT`. `jitpack.yml` uses `openjdk21`; the daemon then provisions JDK 25 from `gradle-daemon-jvm.properties`. Lint skipped in the JitPack install.
18. Demo applies `google-services` only if `demo/google-services.json` exists (file is git-ignored). Demo minSdk 26 (Roviora apps).
19. compileSdk/targetSdk 37 is installed and used. AGP kept at 9.3.3 (lint notes 9.5.3 exists).

Session 2:
20. **Single-ad loads, not the Next-Gen Preloader API**: the waterfall (try ID 1, then 2…), per-unit backoff and expiry are ours, which the preloader doesn't model. Revisit if Google adds waterfall support to it.
21. **Waterfall per load attempt**: one attempt = walk all IDs in order; the attempt fails only if all fail; backoff is per attempt. `max_attempts` < 1 is treated as 1.
22. **Lazy preload** starts on a placement's first trigger (that trigger usually skips NOT_READY unless `load_timeout_ms` covers the load). `isRewardedReady` counts as a trigger for lazy rewarded units.
23. **A trigger never cuts a backoff short** (no tight retry loops when users tap repeatedly); it only restarts a unit whose retries were exhausted.
24. **Daily cap blocks preloading** for interstitial / RI / app open, not for rewarded (user-initiated, not capped by CONFIG.md).
25. **Wait outcomes**: load timeout → SKIP(NOT_READY); app backgrounded / Activity destroyed / not resumed / lock held → SKIP(BUSY). No new SkipReason values.
26. **Loading overlay** shown during the load wait and for `loading_overlay_ms` before an interstitial / rewarded interstitial that is already ready (not before rewarded — the user asked for it).
27. **`reward_if_unavailable` applies to REWARDED only**; rewarded interstitial is an interstitial with a bonus and never grants without being watched.
28. **App open**: the cold start counts once per process (only the first `runSplash`); a splash re-created on a warm return is handled by the resume rules. Excluded screens defer a return to the next screen, but only within `cold_start_timeout_ms + 2 s` of the return (so it never fires minutes later mid-use). Excluded screens don't apply to the cold start itself (the splash is usually excluded). The resume check runs after the Activity's lifecycle reaches RESUMED (posted), so the "resumed" check sees the truth.
29. **`suppressNextAppOpen()` is consumed by the next return**, and also cleared if the user comes back without the process ever going to the background (a picker shown over the app), so it can't swallow a later genuine return.
30. **Consent late answer**: if the UMP info update misses the splash budget, its later answer is still applied, and the SDK initialises then (found on a fresh install where the update took > 3.5 s).
31. **Simulate no fill** uses an invalid test-publisher unit ID (`ca-app-pub-3940256099942544/0000000000`; the server answers an error rather than a true NO_FILL, which is enough to exercise every no-ad path). Debug only.
32. `ConsentUpdated` is emitted once per change in (canRequestAds, privacyOptionsRequired).

## Carried over
- Session 3: banner, native, revenue analytics, DebugPanelActivity (`openDebugPanel` opens Ad Inspector until then).
- Simulator does not yet expose the app-open chain (`Gatekeeper.evaluateAppOpen` exists).
- Not verified here: a run *with* a real `google-services.json` (only the no-Firebase path was run on the emulator).
- Meta mediation fill not verifiable with Google's sample app ID (needs a real AdMob app + Meta mediation group).
- `setPremium(false)` re-showing banners/natives: Session 3 (banners/natives don't exist yet).
- Revenue (`onAdPaid`) is logged and emitted but not yet sent to Firebase Analytics: Session 3.

## Verified on emulator (API 36), Session 1
- Counter preset (1/3/daily, cooldowns 0, grace 0): #2, #5, #8 SHOW, rest SKIP(COUNTER); Next day restarts at #1.
- after_show preset: SHOW at #2, then every 3rd trigger (count restarts at 1).
- Trigger ×100: SKIP(CAP) after 6 shows/session. Premium → PREMIUM, Consent off → CONSENT, Ad ready off → NOT_READY.
- App defaults (override reset): new user → GRACE; next session → COOLDOWN 45 s after a show, SHOW again after +1 min.
- Broken JSON override → "REJECTED, previous config kept: unparseable JSON…", status shows the error, logcat warns.
- No `google-services.json`: runs, "Firebase not initialised", SDK initialises after consent, no crash.

## Verified on emulator (API 36), Session 2
- Interstitial, rewarded, rewarded interstitial and app open: Google test ads shown (waterfall[0]); onDone ×1 after close; rewarded / RI onReward ×1; reload after each show.
- Rotation twice with the interstitial up → onDone ×1 after Close.
- Simulate no fill → units go BACKOFF; trigger waits 5 s with "Loading ad…" overlay → SKIP(NOT_READY), onDone ×1. Home during the wait → SKIP(BUSY) BACKGROUND, onDone ×1. "Show, then finish Activity" → SKIP(BUSY), onDone ×1.
- Airplane mode: reload fails with NETWORK_ERROR and backs off 2 s → 4 s → 8 s; next trigger times out → onDone ×1.
- Skip reasons through the real API, each onDone ×1: COUNTER, COOLDOWN, PREMIUM, CONSENT (rewarded also onReward ×1 via reward_if_unavailable), NOT_READY, BUSY; GRACE on the first launch.
- App open: cold start in runSplash (onDone after close); after 12 s away → shown; after 2 s → SKIP(COOLDOWN); photo picker with suppression → nothing, and a later genuine 12 s return → shown; suppressNextAppOpen + Home 12 s → SKIP(DISABLED) suppressed; Home while an interstitial is up, back after 12 s → SKIP(BUSY); return onto ExcludedDemoActivity → nothing there, nothing later on Main; second runSplash in the same process → no cold-start ad, onDone ×1.
- Short expiry (30 s) → `interstitial_main expired after 30s: discarded`, Expired event, reloaded.
- Premium on → cache cleared, SKIP(PREMIUM); off → all units reload.
- Build gate `:adkit:assembleRelease :demo:assembleDebug lint :adkit:publishToMavenLocal`: BUILD SUCCESSFUL, lint 0 errors (adkit 5 / demo 6 warnings).
