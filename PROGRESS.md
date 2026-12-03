# PROGRESS — AdKit

## Session log
| Session | Title | Status |
|---|---|---|
| 1 | Foundation: project, config engine, consent, rules engine, harness | ✅ done (2026-12-03) |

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

## Carried over
- Session 2: UnitCache, WaterfallLoader (retry/backoff), expiry, interstitial / rewarded / rewarded interstitial / app open (AppOpenManager + cold start in runSplash), loading overlay, `isRewardedReady`, premium teardown of loaded ads.
- Session 3: banner, native, revenue analytics, DebugPanelActivity (`openDebugPanel` opens Ad Inspector until then).
- Simulator does not yet expose the app-open chain (`Gatekeeper.evaluateAppOpen` exists).
- Not verified here: a run *with* a real `google-services.json` (only the no-Firebase path was run on the emulator).

## Verified on emulator (API 36), Session 1
- Counter preset (1/3/daily, cooldowns 0, grace 0): #2, #5, #8 SHOW, rest SKIP(COUNTER); Next day restarts at #1.
- after_show preset: SHOW at #2, then every 3rd trigger (count restarts at 1).
- Trigger ×100: SKIP(CAP) after 6 shows/session. Premium → PREMIUM, Consent off → CONSENT, Ad ready off → NOT_READY.
- App defaults (override reset): new user → GRACE; next session → COOLDOWN 45 s after a show, SHOW again after +1 min.
- Broken JSON override → "REJECTED, previous config kept: unparseable JSON…", status shows the error, logcat warns.
- No `google-services.json`: runs, "Firebase not initialised", SDK initialises after consent, no crash.
