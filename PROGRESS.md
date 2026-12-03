# PROGRESS — AdKit

## Session log
| Session | Title | Status |
|---|---|---|
| 1 | Foundation: project, config engine, consent, rules engine, harness | ✅ done (2026-12-03) |
| 2 | Full-screen formats: cache, waterfall, interstitial, rewarded, RI, app open, splash | ✅ done (2026-12-03) |
| 3 | Banner, native, revenue analytics, Meta privacy/test mode, debug panel | ✅ done (2026-12-03) |
| 4 | Harden and ship 1.0.0 (conformance, robustness, R8, docs, JitPack) | ✅ done (2026-12-03) — **1.0.0 released** |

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

## Session 3 — what exists
- `formats/banner/BannerBinding`: one binding per container, driven by `engine.inlineState` (config × premium × consent × SDK ready × simulate no fill). Sizes `adaptive_anchored` (container width) / `banner_320x50` / `medium_rectangle`; collapsible top/bottom via the `collapsible` extras bundle; `reserve_space` keeps the height while waiting/loading; no fill, ads off, premium, placement/format off → collapsed to 0 (GONE). Waterfall per load, backoff retries stay collapsed, loads only while STARTED, destroyed on ON_DESTROY. Public `AdKitBannerView` (`app:adkit_placement`) binds itself on attach.
- `core/NativePool`: per-unit pool (capacity = max `pool_size` of the unit's enabled native placements, 1–5), single-ad loads through the waterfall with backoff, 1 h expiry, refill after take; eager units preloaded. `formats/nativead/NativeBinding` + `NativeRenderer`: templates `adkit_native_small` / `adkit_native_medium` or a custom layout (view-ID contract in README), theme colours via `adkit_native*` attrs → Material/AppCompat attrs → fallbacks. Public `AdKitNativeList` (ads every `extras.every_n_items` in a RecyclerView).
- `analytics/AdKitAnalytics`: every `AdKitEvent` passes through it; `basic` = `adkit_show / adkit_click / adkit_skip / adkit_config_error` + `ad_impression` (value, currency, ad_source, ad_format, ad_unit_name, ad_platform=AdMob) from `onAdPaid`; `verbose` adds `adkit_request / adkit_loaded / adkit_failed`. No Firebase → debug log only.
- `core/MetaMediation`: Meta Limited Data Use (`setDataProcessingOptions(["LDU"],0,0)`, or `[]` when `metaLimitedDataUse=false`) and Meta test mode (on whenever AdKit uses test ads; `metaTestDeviceHashes`), applied before `MobileAds.initialize` and re-applied on config change.
- `ui/DebugPanelActivity`: status (premium, consent, SDK, test ads, Firebase, last fetch, override), counters/caps/cooldowns per placement + "Reset counters", ad caches (full-screen, native pools, banners), last 50 events, last 50 warnings/errors, resolved config with sources; "Force fetch config", "Open Ad Inspector". Opens only for debuggable hosts or `debug_panel = true`.
- Public additions: `AdKit.unbind(container)`, `AdKit.isInlineEnabled(placement)`, `AdKitOptions.metaTestDeviceHashes / metaLimitedDataUse / nativeLayouts`, events `Impression`, `Paid`.
- Demo: Banner screen (XML adaptive, 320×50, MREC, collapsible bottom; simulate no fill, premium, re-bind), Native screen (small + medium, RecyclerView with `list_native` every 5 items), `home_banner` above the bottom nav.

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


Session 3:
33. **Meta does not bid on adaptive banners** (Meta's adapter supports fixed 320×50 / MREC only). Placements that need Meta banner demand should use `banner_320x50` or `medium_rectangle`.
34. **No banner pause/resume**: the Next-Gen `AdView` has only `loadAd` / `destroy`; AdKit loads only while the owner is STARTED and destroys on ON_DESTROY.
35. **Meta LDU on by default** with country/state 0/0 (Meta geolocates), set before mediation init as Meta requires. Hosts opt out with `metaLimitedDataUse = false`.
36. **Meta test mode follows AdKit's test-ads decision** (debuggable or `test_mode`), so the demo always runs Meta in test mode.
37. **Small native template has no MediaView**. Meta native requires one, so a small-template placement filled by Meta needs a Meta "Native Banner" placement in the mediation group; the medium template is the safe default.
38. **`ad_impression` is logged by AdKit** from `onAdPaid`. If the host also links AdMob to Firebase (automatic `ad_impression`), revenue may be counted twice — link one or the other. `ad_unit_name` = AdKit unit key (stable across waterfall IDs).
39. **Placement `template` from config wins over the code's `template`**; null in config → the code's value; `customLayout` in code always wins.
40. **Single native loads, not multi-ad loads** (Google: don't use multi-ad requests with mediation).
41. **Re-binding a container to the same placement + owner is a no-op** (keeps the shown ad on RecyclerView rebinds of the same holder); a different placement releases the old ad first.
42. **SDK callbacks never capture a binding**: found with LeakCanary — the SDK keeps banner refresh / native event callbacks in delayed tasks after `destroy()`, which held the destroyed Activity through `BannerBinding.owner`. Callbacks are now top-level functions over (engine, placement, unit) and the load continuation is released once it fires. After the fix: 0 application leaks (a destroyed banner Activity is held briefly by the WebView's native teardown, gone on the next dump).


Session 4 (phase 1, rule conformance):
43. **Grep audit**: no legacy `com.google.android.gms.ads` imports; no literal text in layouts or Toasts; no hex colours outside `values/colors.xml` except the demo's stock launcher-icon vectors (demo only, not shipped; left as is); no `commit()`; no Activity stored in a field (only `WeakReference`s in ActivityTracker); every load goes through `UnitResolver.waterfall`, which returns only Google test IDs when debuggable or `test_mode`; `explicitApi()` and `resourcePrefix` enforced by the build.
44. **StrictMode (demo debug, log-only)** found 6 main-thread disk reads, all AdKit's: opening SharedPreferences in constructors and UMP's `getConsentInformation`. Fix: every prefs file is opened lazily and warmed on `Dispatchers.IO` at `start()`; UMP is opened on IO (`ConsentManager.warm`), consent getters answer from the published state until then; SDK early-init moved after the warm-up. Result: 0 AdKit violations over two cold runs (third-party SDK violations remain, out of scope).
45. Public entry points now all guarded (`forceFetchConfig`, `createSimulator`, `openDebugPanel` were not); `showInterstitial/Rewarded/RI` have a last-resort catch that still completes `onDone`.
46. **Show watchdog**: if the SDK gives neither "shown" nor "failed to show" within 15 s of `show()`, AdKit ends the attempt (onDone fires, the full-screen lock is freed). A late "shown" after that is logged only.


Session 4 (phase 2, robustness — all on the API 36 emulator):
47. **200 rapid interstitial triggers** in one frame (demo "Interstitial ×200"): 1 shown, 199 `onDone` exactly once (SKIP COUNTER/BUSY/NOT_READY), 0 duplicates, the shown one's `onDone` after close. No crash.
48. **Premium on while an interstitial is on screen** (demo "Show, premium on after 4 s"): the ad stays until the user closes it (taking it down mid-impression would be worse for the user and policy), `onDone` once at close, cache cleared, home banner hidden, nothing reloaded after the close.
49. **Process death with an ad on screen** (Home, `am kill`, relaunch): Android re-creates the SDK's AdActivity in the new process; it finishes itself and the app lands on MainActivity. No crash; AdKit starts clean (lock and callbacks are per process).
50. **Config change mid-session** (override `ads_enabled:false` then reset): banner hidden + cache cleared immediately, triggers SKIP(DISABLED) with `onDone` once (rewarded grants via `reward_if_unavailable`); reset → banner and units reload; counters keep counting.
51. **Consent revoked** (UMP reset): cache cleared, triggers SKIP(CONSENT). **Bug fixed**: a banner already on screen was kept in the "waiting for consent" state, and its auto-refresh would keep requesting ads; it is now destroyed and the container collapsed. Re-gathering consent reloads it.
52. **Airplane mode for a whole session**: splash completes in 6 s (bounded), every call completes once, units back off 2→4→8→16→32 s and stop after `max_attempts`; banners stop after 6 failures and stay collapsed. **Bug fixed**: `setSimulateNoFill` with an unchanged value reset all backoffs (the Banner screen's switch did that on open); now a no-op. Recovery after the network returns happens on the next trigger / screen / session (no connectivity listener: decided against a new permission and code path for 1.0).
53. **No Firebase**: the demo has no `google-services.json`; every run of Sessions 1–4 is that host. Minify: phase 3.


Session 4 (phase 3, R8):
54. **`:demo` release = R8 on (`optimization.enable = true`), no app-side keep rules**, signed with the debug key for local installs. The demo's defaults now set `test_mode: true` and `debug_panel: true` so its non-debuggable release build still requests only Google test units (rule 5) and keeps the debug panel; this also exercised the `test_mode` path for the first time.
55. **Consumer rules narrowed**: the old `-keep public class com.roviora.adkit.** { public *; }` kept every class, because Kotlin `internal` is public in bytecode, so nothing of AdKit was shrunk. Now only the public package `com.roviora.adkit.*` is kept (all public types live there, rule 11); internals are renamed (e.g. `AdKitEngine → r5`). AdKitBannerView (XML) and DebugPanelActivity (manifest) are kept by AAPT's generated rules; the Meta adapter keep stays.
56. Verified on the minified release: cold-start splash, interstitial, rewarded (onReward), rewarded interstitial, app open on return, all banner sizes + collapsible, both native templates + list (validator: no issues), debug panel. Impression and Paid events for every inline placement. No ClassNotFound / NoSuchMethod. Meta adapter class names survive R8 (mapping.txt).


Session 4 (phase 4, docs):
57. **CONFIG.md now matches the code**: a "Range" column from the validator; the exact gate order (rewarded skips steps 5–8; format mismatch → DISABLED; wait outcomes; 15 s watchdog); the app-open chain as coded; native `template` absent = the code's template (`bindNative` MEDIUM, `AdKitNativeList` SMALL), not "medium"; `load_timeout_ms` also valid for rewarded; `loading_overlay_ms` covers rewarded interstitial too; native expiry 1 h; analytics params as sent.
58. **remote-config-template.json** has every key at its library default plus one example placement per format, and `"units": {}`: placeholder IDs pasted into Firebase would override the app's real waterfalls, so remote `units` are left for the developer to add on purpose.
59. CHANGELOG collapsed to one line for 1.0.0 (the Session 1–3 "Unreleased" lines were never tagged).


Session 4 (phase 5, publish):
60. Version: `VERSION` env (JitPack sets it to the tag), else `1.0.0`. Tag `1.0.0` on `865c426`; `origin` = `https://github.com/fenil-vavaiya/adkit.git` (the remote did not exist locally; the GitHub repo was empty and public), `main` and the tag pushed.
61. **JitPack**: build for `1.0.0` OK on the first try (JDK 21 image, `./gradlew :adkit:publishToMavenLocal -x lint`, 1 m 18 s). Artifact reported by the log: **`com.github.fenil-vavaiya:adkit:1.0.0`** (aar, module, pom, sources).
62. **Consumer check** (throwaway project outside the repo, JitPack as the only non-Google repo, no mavenLocal): resolves, the legacy `play-services-ads` modules are absent from its runtime classpath (only `play-services-ads-identifier`), builds, and on the emulator AdKit initialises, consent resolves, `runSplash` completes, SDK COMPLETE, a test banner loads. The consumer needed its own AppCompat: AdKit's UI dependencies are `implementation`, so they don't leak into hosts' compile classpath (intended).
63. `.idea/*` files tracked since Session 1 were left untouched (IDE noise, nothing sensitive); new `.idea` files were not added.

## Carried over
- Simulator does not yet expose the app-open chain (`Gatekeeper.evaluateAppOpen` exists).
- Not verified here: a run *with* a real `google-services.json` (only the no-Firebase path was run on the emulator).
- Meta mediation fill not verifiable with Google's sample app ID (needs a real AdMob app + Meta mediation group).
- Firebase DebugView check of analytics events: needs `demo/google-services.json` (not present here); events verified via AdKit's debug log only.
- Ad Inspector showing Meta in the mediation chain: needs a real AdMob app ID with a Meta mediation group; with Google's sample app ID it shows the sample's networks (AdColony, AppLovin, Liftoff).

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

## Verified on emulator (API 36), Session 3
- `home_banner` adaptive (411×64) above the nav; Config override `{"ads_enabled":false}` → "banner hidden: ads off", no gap; reset → reloads.
- Banner screen: 320×50, MREC 300×250, collapsible (expanded overlay + collapse chevron). Simulate no fill → every banner collapses, no empty box; off → reload. Premium on → all hidden; off → reload.
- Native screen: small + medium templates render with theme colours; AdMob native validator "No implementation issues found"; list ads every 5 rows while scrolling.
- `ad_impression` with value 0.0, currency USD, ad_source (Reservation campaign / Mediated house ads) for banner and native.
- LeakCanary after Native screen + Banner screen + leaving: first run found 2 leaks (SDK callbacks → binding → Activity), fixed (decision 42); re-run: 0 application leaks.
- Debug panel: all sections; Reset counters (today 18/20 → 0/20); Ad Inspector opens (ad units Fill, adapters list).
- Meta LDU + test mode applied before SDK init (logcat).
- Build gate: BUILD SUCCESSFUL, lint 0 errors (adkit 9 / demo 6 warnings).

## Verified on emulator (API 36), Session 4
- StrictMode (demo debug): 0 AdKit main-thread disk/network violations over two cold runs with every format exercised.
- Robustness: 200 rapid triggers; premium on mid-ad; process death with an ad up; kill switch mid-session; consent revoked and re-gathered; a whole session in airplane mode — every callback exactly once, no crash (details: decisions 47–53).
- R8: minified, non-debuggable demo release (`test_mode` on) — every format, debug panel, no missing classes; AdKit internals obfuscated.
- JitPack 1.0.0 consumed by a fresh app: resolves, builds, initialises, banner loads.
- Build gate after each phase: BUILD SUCCESSFUL, lint 0 errors (adkit 9 / demo 6 warnings).
