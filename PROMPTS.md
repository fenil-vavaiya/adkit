# PROMPTS.md — AdKit

Paste one session at a time into Claude Code. Each session ends with a buildable library + demo app and a "Test on device" list. Sessions 1–4 run in the **AdKit** project. The last prompt runs in the **PDF app** project, after AdKit 1.0.0 is published. If a session stops midway (usage limit, power cut, closed terminal), use "Resume an interrupted session" at the end of this file.

**Before Session 1:**
1. Replace `fenil-vavaiya` in `CLAUDE.md` and this file with your GitHub username.
2. Create an empty **public** GitHub repo named `adkit`.
3. In Android Studio: new project → **Empty Views Activity**, name `AdKit`, package `com.roviora.adkit.demo`, Kotlin, minSdk 24.
4. Put `CLAUDE.md`, `CONFIG.md` and `PROMPTS.md` in the project root. `git init`, add the GitHub remote, commit.
5. Optional but recommended: create a Firebase project "AdKit Demo", add an Android app with package `com.roviora.adkit.demo`, and put its `google-services.json` in the `demo/` folder after Session 1 renames `app` → `demo`. Without it the demo runs on local defaults only.

No AdMob or Meta account is needed for Sessions 1–4: everything uses Google's official test IDs.

---

## Session 1 — Foundation: project, config engine, consent, rules engine, harness

```
Read CLAUDE.md and CONFIG.md fully. Create PROGRESS.md. This is Session 1: foundation.

BUILD
1. Project: rename module `app` → `demo`; add Android library module `adkit` (package com.roviora.adkit). Version catalog, Kotlin explicitApi() for :adkit, resourcePrefix "adkit_", consumer-rules.pro, ViewBinding in :demo, Compose OFF, no test deps or test source sets. compileSdk/targetSdk 37 (fallback 36), minSdk 24.
2. Dependencies per CLAUDE.md §3: GMA Next-Gen SDK (latest stable 1.x), Meta adapter with the legacy play-services-ads / -lite exclusions declared on :adkit's dependency so hosts inherit them, Firebase BoM (config, analytics), lifecycle-process, coroutines. Add everything now so later sessions don't touch Gradle setup. Fetch Google's current Next-Gen "Get started" and "Mediation → Meta" docs first and follow them exactly.
3. Publishing: maven-publish for :adkit (groupId com.github.fenil-vavaiya, artifactId adkit, release component, sources jar), jitpack.yml with the JDK the current AGP needs. :demo is never published. `./gradlew :adkit:publishToMavenLocal` must work.
4. util/: Logger (tag "AdKit", on only when options.logging), CompletionGuard (fires a callback exactly once, thread-safe), lifecycle helpers, a Clock interface (system clock + a fake clock the simulator controls).
5. config/: the full CONFIG.md schema as Kotlin data classes with library defaults; JSON parser + validator using org.json (platform, no extra dep); deep merge (library → app defaults → last good remote → fresh remote → local override); LastGoodStore on SharedPreferences; RemoteConfigSource (fetchAndActivate with bounded wait, min fetch interval 1 h release / 0 debuggable, real-time listener, works with no FirebaseApp). Expose the resolved config as StateFlow plus "source of each value" for the harness.
6. consent/: ConsentManager over UMP — request consent info at init, show the form when required, canRequestAds gate, privacy-options-required flag + showPrivacyOptions(activity). Debug geography (EEA) selectable from the demo.
7. core/SdkInitializer: Next-Gen SDK init off the main thread after consent allows requests, test device registration, Meta adapter initialisation per the docs, test-ID substitution in debuggable hosts (CLAUDE.md rule 5).
8. rules/: SessionTracker (process start or ≥ session_timeout_min in background), CounterStore (per placement, resets never/session/daily/after_show), CapStore (per-session, per-day, cooldowns), Gatekeeper implementing CONFIG.md §4 exactly, returning SHOW or SKIP(reason). Pure logic driven by Clock so the simulator can fast-forward.
9. Public AdKit object with init(...), the config/consent/privacy APIs, setPremium, events SharedFlow, placementExtra. Format methods exist as stubs that complete immediately with SKIP(NOT_READY) (real in Session 2–3), so the API shape from CLAUDE.md §4 compiles from day one.
10. Demo harness: Config tab (resolved config with per-key source, last fetch, Force fetch, paste local override, Reset override) and Simulator tab (placement picker, Trigger, Trigger ×100, Next day, New session, Become new user, Premium toggle, fake-clock time, scrolling SHOW/SKIP(reason) log with counter values). demo/res/raw/adkit_defaults.json uses the CONFIG.md §2 example with Google test unit IDs.

DONE WHEN
- Simulator, with start_after 1 / show_every 3 / reset daily and cooldowns at 0: triggers #2, #5, #8 … SHOW, the rest SKIP(COUNTER); "Next day" restarts at #1. With after_show, the count restarts after each SHOW. Grace, caps, cooldowns and premium each produce their skip reason.
- A broken JSON pasted as override is rejected, the previous config stays, and the log says why.
- App runs with and without google-services.json.
- `./gradlew :adkit:assembleRelease :demo:assembleDebug lint :adkit:publishToMavenLocal` passes, 0 errors.

End with the session report from CLAUDE.md §6.
```

**Test on device:** open the demo → Config tab shows defaults with sources → paste a JSON turning `pdf_saved` to `show_every: 5` → Simulator → Trigger ×100 → pattern changes → paste broken JSON → rejected → Next day / New session / Premium on → reasons change.

---

## Session 2 — Full-screen formats: cache, interstitial, app open, rewarded

```
Read CLAUDE.md, CONFIG.md, PROGRESS.md. This is Session 2: every full-screen format, done properly. Fetch the current GMA Next-Gen docs for interstitial, rewarded, rewarded interstitial and app open before writing each one; no legacy SDK APIs.

BUILD
1. core/UnitCache + WaterfallLoader: one cache per unit key; try waterfall IDs in order; first fill wins (record the index); exponential backoff per retry.*; expiry per CONFIG.md §5 (app open 4 h, others 1 h); reload after show when preload ≠ off; no loads while ads off / premium / placement disabled / daily cap reached. Preload modes eager / lazy / off. All load work off the main thread.
2. core/FullscreenLock: one full-screen ad at a time across all formats.
3. Interstitial: AdKit.showInterstitial(activity, placement) { onDone } through the Gatekeeper; load_timeout_ms wait with the optional loading overlay (ui/LoadingOverlay, strings en/hi/gu); onDone exactly once in every outcome (shown→closed, skip, show failed, timeout, Activity destroyed or not resumed, process going to background mid-wait).
4. Rewarded + rewarded interstitial: isRewardedReady, showRewarded(activity, placement, onReward) { onDone }, reward_if_unavailable, user-initiated rules from CONFIG.md §3.
5. App open (formats/appopen/AppOpenManager): ProcessLifecycleOwner + ActivityLifecycleCallbacks to know the current Activity; resume rules (min_background_sec, cooldowns, skip_after_fullscreen_sec, excluded_screens, caps); suppressNextAppOpen() consumed on the next return; never over another full-screen ad.
6. runSplash(activity) { onDone }: consent → remote config fetch → cold-start app open, all inside cold_start_timeout_ms total; onDone exactly once.
7. setPremium(true) releases every loaded ad and cancels loads; false lets loading resume.
8. Events: emit AdKitEvent for load/show/dismiss/fail/skip/reward on AdKit.events (analytics comes in Session 3).
9. Demo Formats tab: buttons per placement and format, live cache state per unit (empty / loading / ready / expired, age, filled waterfall index, retry attempt), "Suppress next app open", "Simulate no fill" (swap in an invalid unit ID), and a splash demo Activity using runSplash.

DONE WHEN
- Every format shows Google test ads on an emulator.
- onDone fires exactly once (log a counter per call) for: shown and closed, every skip reason, no fill, airplane mode, rotation while the ad is up, Home pressed during the load wait, Activity finished before the ad loaded.
- App open: appears after ≥ min_background_sec away; not after a shorter break; not after returning from the system photo picker when suppressNextAppOpen() was called; not over an interstitial; not on an excluded screen.
- Expired ads are discarded and reloaded (use the fake clock or a short debug expiry).
- Build command from CLAUDE.md §1 passes, 0 errors.

End with the session report.
```

**Test on device:** demo → Formats → interstitial for `pdf_saved` several times (counter and cooldown respected) → rewarded → reward toast → Home, wait 35 s, return → app open → Home, return after 5 s → no app open → "Suppress next app open", open the photo picker and come back → no app open → splash demo → app open within the timeout or straight through.

---

## Session 3 — Banner, native, analytics + revenue, Meta mediation, debug panel

```
Read CLAUDE.md, CONFIG.md, PROGRESS.md. This is Session 3. Fetch the current GMA Next-Gen docs for banner (adaptive, collapsible), native, paid events / impression-level revenue, Ad Inspector, and Mediation → Meta Audience Network before coding.

BUILD
1. Banner: AdKit.bindBanner(container, lifecycleOwner, placement) and an AdKitBannerView for XML use. Sizes adaptive_anchored / banner_320x50 / medium_rectangle, collapsible off/top/bottom, reserve_space behaviour (keep height while loading, collapse to 0 on no fill or ads off/premium — never leave an empty box). Pauses/resumes/destroys with the lifecycle. Reacts live to config changes and premium.
2. Native: AdKit.bindNative(container, lifecycleOwner, placement, template) with small and medium XML templates (AdChoices, "Ad" badge, headline, body, icon, media, CTA; colours from host theme attrs with fallbacks; strings en/hi/gu) and a custom-layout option with a documented view-ID contract. Native pool per unit (pool_size) for lists, plus a small helper the host can use to insert native ads every N items in a RecyclerView (reads extras.every_n_items).
3. Analytics: analytics/AdKitAnalytics on Firebase Analytics per CONFIG.md §6 and analytics.level; ad_impression with value/currency from the SDK's paid-event callback, plus ad source (mediation network) when available. No-ops cleanly without Firebase.
4. Meta Audience Network: complete the mediation setup per Google's and Meta's docs — adapter initialisation, Meta test mode for the demo, Meta's privacy settings (data processing options for US states) as the docs require. Note in PROGRESS.md that Meta does not bid on adaptive banners.
5. Debug panel (ui/DebugPanelActivity, opened by AdKit.openDebugPanel when the host is debuggable or config debug_panel = true): resolved config + sources, consent state, premium state, counters/caps/cooldowns per placement with "Reset counters", cache state per unit, last 50 events and errors, "Force fetch config", "Open Ad Inspector".
6. Demo: Banner screen (all sizes, collapsible), Native screen (both templates + a RecyclerView list with ads every N items), Debug tab button.

DONE WHEN
- Banners: no empty gap on no fill; collapse when ads_enabled turns false via the Config tab; collapsible banner works.
- Natives render in both templates and in the list; no leaks after scrolling and leaving (LeakCanary in :demo debug).
- Ad Inspector shows the mediation chain including Meta for test requests.
- Analytics events appear in Firebase DebugView (when google-services.json is present); ad_impression carries value and currency.
- Build command from CLAUDE.md §1 passes, 0 errors.

End with the session report.
```

**Test on device:** demo → Banner screen → each size → Config tab, set `ads_enabled: false` → banner collapses → back on → Native screen → scroll the list → Debug → Ad Inspector → open the debug panel → reset counters → Firebase DebugView shows `adkit_show` / `ad_impression`.

---

## Session 4 — Harden and ship 1.0.0 (AUTORUN)

```
Read CLAUDE.md, CONFIG.md, PROGRESS.md. This is Session 4: harden and ship AdKit 1.0.0. Run ALL phases in order WITHOUT stopping to ask me anything; log every judgement call in PROGRESS.md. After each phase the CLAUDE.md §1 build command must pass, then commit "Session 4.<n>: <phase>".

STOP-LIST: Compose; tests; legacy com.google.android.gms.ads APIs; paid/keyed dependencies; weakening any CLAUDE.md rule; real ad unit IDs anywhere in the repo.

PHASE 1 — Rule conformance: grep-verify every CLAUDE.md rule (explicit API, resource prefix, no hardcoded strings/colours, every public entry point guarded, CompletionGuard on every callback path, no main-thread disk I/O, weak Activity refs, test IDs in debuggable hosts). StrictMode in :demo debug; fix every violation.
PHASE 2 — Robustness: process death during a full-screen ad; config change mid-session; consent revoked; airplane mode for a whole session; 200 rapid triggers; premium toggled while an ad is on screen; host with no Firebase; host with minify on.
PHASE 3 — R8: :demo release build with minifyEnabled true using only consumer-rules.pro; verify every format still works. Fix the rules.
PHASE 4 — Docs:
  - README.md: what AdKit is; 10-step integration (JitPack repo, dependency line, Firebase + google-services, AdMob app ID, AdKit.init, runSplash, placements, defaults JSON, privacy options in Settings, suppressNextAppOpen before pickers/billing); full public API reference; native custom-layout view-ID contract; Meta setup checklist (Meta Business account, app-ads.txt, AdMob mediation group, bidding); release checklist for host apps (real unit IDs from AdMob, app-ads.txt on the developer website, Play Console "Contains ads" and Data safety updates).
  - CONFIG.md: update to match the code exactly.
  - remote-config-template.json: the full schema with comments removed, ready to paste into the Firebase console.
  - CHANGELOG.md: "1.0.0 — first release".
PHASE 5 — Publish: set version 1.0.0, commit, tag `1.0.0`, push the branch and tag to origin. Then in a throwaway project OUTSIDE this repo, add the JitPack repository and `com.github.fenil-vavaiya:adkit:1.0.0` (use the exact coordinate JitPack's build log shows), build it, and confirm it resolves and initialises. Write the confirmed coordinate into README.md. If the JitPack build fails, read its log, fix, tag 1.0.1, and repeat.

End with one final report: commits, what shipped per phase, decisions, BLOCKED, the confirmed JitPack coordinate, and a "Needs my hands" list (real AdMob/Meta accounts and unit IDs, app-ads.txt, Firebase projects per app, real-device show-rate check after a few days).
```

**Before starting it:** commit everything, make sure `git push` works from this machine (GitHub login), run in normal mode, not Plan mode.

---

## PDF app — integrate AdKit (run in the PDF app project, after 1.0.0 is published)

**Before starting:**
1. In AdMob: add the PDF app, create the ad units (app open, interstitial, rewarded, banner, native — optionally a "high floor" unit for interstitial), set up a mediation group with Meta Audience Network bidding.
2. In Firebase: add the PDF app (if not already), download `google-services.json` into the app module.
3. Have the real AdMob app ID and unit IDs ready to paste when Claude Code asks for them at the end (or put them in `local.properties`).

```
Read this project's CLAUDE.md, DESIGN.md and PROGRESS.md (if present). This session integrates AdKit, Roviora Lab's ads library, published on JitPack as com.github.fenil-vavaiya:adkit:1.0.0. Its README.md and CONFIG.md are in the GitHub repo fenil-vavaiya/adkit — read both first. Don't ask me questions mid-session; log decisions in PROGRESS.md.

BUILD
1. Remove any existing ads SDK (legacy play-services-ads, other ad libraries) and its code. Add the JitPack repository and the AdKit dependency. Add the google-services plugin and Firebase if missing.
2. AdKit.init in the Application class with: the AdMob app ID and unit waterfalls read from BuildConfig fields (values in local.properties, never committed); res/raw/adkit_defaults.json for this app; remoteConfigKey "adkit_config"; logging = BuildConfig.DEBUG.
3. Splash/launch: route the first screen through AdKit.runSplash.
4. Placements: walk the app's flows and choose placements ONLY at natural transitions (e.g. after a PDF is created/saved/exported, after closing a document, leaving the editor), never mid-task. Proposed set: one interstitial placement per natural transition, home/list banner, native ads in the file list, and rewarded only where the user explicitly chooses a bonus. List every placement with its screen and reason in PROGRESS.md, and put each in adkit_defaults.json with conservative values from CONFIG.md §8.
5. Call AdKit.suppressNextAppOpen() before every external intent the app launches (document/photo pickers, share sheet, camera, billing, Play review).
6. Premium: if the app has purchases, connect AdKit.setPremium to the entitlement; if not, leave it false and add a TODO.
7. Settings: add "Privacy options" (AdKit.showPrivacyOptions) when AdKit.isPrivacyOptionsRequired.
8. Write remote-config-adkit.json in the project root — this app's full adkit_config, ready to paste into the Firebase console.
9. In debug builds, a hidden way to open AdKit.openDebugPanel (e.g. long-press the version row in Settings).

DONE WHEN
- Debug build shows test ads at every placement; every flow continues normally when an ad is skipped or fails.
- With ads_enabled false in Remote Config, no ads appear and banners/natives leave no gaps.
- Release build (minify on) builds and runs.
- PROGRESS.md lists: placements, defaults, and a release checklist — real IDs in local.properties, app-ads.txt live on the developer website, Play Console "Contains ads" = Yes, Data safety form updated for the ads SDK's data collection, then a staged rollout.

End with the session report and a "Test on device" checklist.
```

---

## Resume an interrupted session

Use this when a session stopped before its final report. Paste it into the same Claude Code session if it's still open, or into a new one. Replace `N` with the session number.

```
Resume Session N from where it stopped. Do not start the session over.

1. Read CLAUDE.md, CONFIG.md and PROGRESS.md, then find the Session N prompt in PROMPTS.md and read it fully.
2. Run `git log --oneline -15` and `git status`. The last "Session N" / "Session N.<n>" commit is the last finished part.
3. Uncommitted changes belong to the unfinished part. Run the CLAUDE.md §1 build command:
   - if it passes, keep the changes and finish that part;
   - if it fails, fix it (3 attempts), otherwise revert only the broken files and redo that part.
   Never discard work that builds.
4. Continue with the rest of the Session N prompt exactly as written, with the same rules and no questions to me.
5. In PROGRESS.md, note where the session was interrupted and resumed, then finish with the full session report.
```

**Before resuming:** run `/usage` to check the limit has reset. If it was the weekly limit, wait for that reset first.
