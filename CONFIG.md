# CONFIG.md — AdKit behaviour and Remote Config schema

Every Roviora app ships its own **defaults JSON** (`res/raw/adkit_defaults.json`) and has its own **Firebase project**, where one Remote Config parameter (`adkit_config`, a JSON string in the same schema) overrides those defaults. Same library, different behaviour per app.

---

## 1. How the effective config is resolved

1. **Library defaults** (in code): safe and conservative — ads on, every placement off unless the app defines it, caps and cooldowns set.
2. **App defaults** (`defaultsJson`): the app's own placements and values. Deep-merged over 1.
3. **Last good remote config** (stored on disk): used on launch, so an offline app still follows the latest remote values.
4. **Fresh remote config** (`adkit_config`): deep-merged over 2, key by key. Missing keys fall back to the layer below.
5. **Local override** (demo/debug panel only): pasted JSON for testing on one device.

Rules:
- Parse and validate off the main thread. Invalid JSON, wrong types or out-of-range values → reject that value (or the whole payload if unparseable), keep the last good config, log it, send `adkit_config_error`.
- Unknown keys are ignored (older library versions must accept newer configs).
- `schema` is an integer (this library: `1`); a payload with a higher `schema` than the library understands is still applied for the keys it knows.
- Remote Config: `fetchAndActivate` at init with a bounded wait (see `runSplash`), minimum fetch interval 1 h in release and 0 in debuggable builds (`AdKitOptions.minFetchIntervalSeconds` overrides it), plus the **real-time listener** so a kill switch applies within seconds. Counters keep counting across config changes.
- A payload that parses but has some bad values: the valid keys are applied, the bad ones dropped and reported (`adkit_config_error`). If the `adkit_config` parameter is absent after a successful fetch, the remote layer is dropped and the last good remote config cleared (the app's defaults apply).
- Every value has a valid range (§3 "Range"); a value outside it is rejected like a wrong type.
- Firebase console features need no code: **conditions** (country, app version, % of users) and **A/B Testing** on `adkit_config`.

---

## 2. Example (the PDF app)

```json
{
  "schema": 1,
  "ads_enabled": true,
  "test_mode": false,
  "debug_panel": false,
  "min_app_version_code": 0,
  "disabled_app_version_codes": [],
  "session_timeout_min": 30,
  "new_user": { "grace_sessions": 1, "grace_minutes": 0 },
  "formats": { "app_open": true, "interstitial": true, "rewarded": true, "rewarded_interstitial": true, "banner": true, "native": true },
  "fullscreen": { "cooldown_sec": 45, "max_per_session": 6, "max_per_day": 20, "loading_overlay_ms": 0 },
  "retry": { "base_delay_ms": 2000, "max_delay_ms": 64000, "max_attempts": 6 },
  "analytics": { "level": "basic" },
  "units": {
    "interstitial_main": ["ca-app-pub-XXX/high", "ca-app-pub-XXX/all"]
  },
  "app_open": {
    "enabled": true,
    "unit": "app_open_main",
    "on_cold_start": true,
    "cold_start_timeout_ms": 3500,
    "on_resume": true,
    "min_background_sec": 30,
    "cooldown_sec": 60,
    "skip_after_fullscreen_sec": 30,
    "excluded_screens": ["SplashActivity", "PurchaseActivity"]
  },
  "placements": {
    "pdf_saved":     { "enabled": true, "format": "interstitial", "unit": "interstitial_main", "start_after": 1, "show_every": 3, "reset": "daily", "cooldown_sec": 0, "preload": "eager", "load_timeout_ms": 0 },
    "unlock_export": { "enabled": true, "format": "rewarded", "unit": "rewarded_main", "preload": "lazy", "reward_if_unavailable": true },
    "home_banner":   { "enabled": true, "format": "banner", "unit": "banner_main", "size": "adaptive_anchored", "collapsible": "off", "reserve_space": true },
    "files_native":  { "enabled": true, "format": "native", "unit": "native_main", "template": "medium", "pool_size": 2, "extras": { "every_n_items": 8 } }
  }
}
```

---

## 3. Field reference

"Range" is what the validator accepts; anything else is rejected and reported.

### Global
| Key | Type / default | Range | Meaning |
|---|---|---|---|
| `schema` | int, `1` | 0–1000 | Config schema version. Higher than the library knows → known keys still apply. |
| `ads_enabled` | bool, `true` | | Kill switch. `false` = no requests, no shows, banners/natives collapsed, loaded ads released. |
| `test_mode` | bool, `false` | | Force Google test ads (and Meta test mode) in release builds (QA). Debuggable builds are always test. |
| `debug_panel` | bool, `false` | | Allow `openDebugPanel` in non-debuggable builds. |
| `min_app_version_code` | int, `0` | ≥ 0 | Ads off below this `versionCode`. |
| `disabled_app_version_codes` | int[], `[]` | | Ads off for exactly these versions. |
| `session_timeout_min` | int, `30` | 1–1440 | A new session starts on process start or after this long in the background. |
| `new_user.grace_sessions` | int, `1` | 0–100 | No **full-screen** ads (except user-chosen rewarded) until this many sessions have passed… |
| `new_user.grace_minutes` | int, `0` | 0–43200 | …and this many minutes since first launch. Banners/natives are allowed during grace. |
| `formats.<format>` | bool, `true` | | `app_open` · `interstitial` · `rewarded` · `rewarded_interstitial` · `banner` · `native`: turns a whole format off. |
| `fullscreen.cooldown_sec` | int, `45` | 0–86400 | Minimum gap between two full-screen ads, from the last *show*. A rewarded ad the user chose neither waits for nor starts it. |
| `fullscreen.max_per_session` / `max_per_day` | int, `6` / `20` | 0–1000 | Caps for interstitial + rewarded interstitial + app open (rewarded is not capped). The day is local midnight to midnight. |
| `fullscreen.loading_overlay_ms` | int, `0` | 0–5000 | If > 0, a "Loading ad…" overlay for this long before an interstitial / rewarded interstitial that is already loaded. |
| `retry.base_delay_ms` | int, `2000` | 500–600000 | First backoff after a failed load (the whole waterfall failed). Doubles per attempt… |
| `retry.max_delay_ms` | int, `64000` | 1000–3600000 | …capped here… |
| `retry.max_attempts` | int, `6` | 0–100 | …and the unit stops after this many attempts until the next trigger, config change or session (`0` is treated as 1). |
| `analytics.level` | `basic` | `off` · `basic` · `verbose` | See §6. |
| `units.<key>` | string[] | non-empty strings | Remote replacement of a unit key's waterfall (ad unit IDs aren't secret). Overrides `AdKitOptions.units`. Ignored in test mode. |

### App open (`app_open`)
| Key | Default | Range | Meaning |
|---|---|---|---|
| `enabled` | `false` | | |
| `unit` | — | | Unit key in `AdKitOptions.units` / `units`. |
| `on_cold_start` | `true` | | Show during `runSplash` if one loads within the splash budget. |
| `cold_start_timeout_ms` | `3500` | 0–15000 | Hard limit for the whole splash wait (consent info + config + ad). The consent *form* itself is not limited (the user is using it). |
| `on_resume` | `true` | | Show when the app returns to the foreground… |
| `min_background_sec` | `30` | 0–86400 | …only after at least this long in the background. |
| `cooldown_sec` | `60` | 0–86400 | Gap between two app open ads. |
| `skip_after_fullscreen_sec` | `30` | 0–86400 | No app open within this long after another full-screen ad *closed*. |
| `excluded_screens` | `[]` | | Activity simple names where app open never shows (a return onto one is deferred to the next screen, for up to the splash budget + 2 s). |

### Placements — common (`placements.<name>`)
| Key | Default | Range | Meaning |
|---|---|---|---|
| `enabled` | `false` | | |
| `format` | — | `interstitial` · `rewarded` · `rewarded_interstitial` · `banner` · `native` | A placement called with the wrong `show…` method skips with `DISABLED`. |
| `unit` | — | | Unit key (shared cache: several placements can use one unit). |
| `preload` | `lazy` | `eager` · `lazy` · `off` | `eager` = load at init (after consent) · `lazy` = start loading on the first trigger, so a later trigger is ready · `off` = never preload (only `load_timeout_ms` can load). |
| `extras` | `{}` | any object | Free-form values the app reads with `AdKit.placementExtra(...)` (e.g. `every_n_items`). |

### Placements — interstitial / rewarded interstitial
| Key | Default | Range | Meaning |
|---|---|---|---|
| `start_after` | `0` | 0–1000000 | Skip the first N triggers. |
| `show_every` | `1` | 1–1000000 | After that, show on every Nth trigger. |
| `reset` | `session` | `never` · `session` · `daily` · `after_show` | When the trigger counter goes back to 0 (`daily` = local midnight). |
| `cooldown_sec` | `0` | 0–86400 | Placement-level gap, on top of the global one. |
| `load_timeout_ms` | `0` | 0–10000 | If > 0 and no ad is ready, wait up to this long for one (with the "Loading ad…" overlay); `0` = never wait. Also valid for rewarded. |

**Counter example:** `start_after: 1, show_every: 3, reset: daily` → in a day, triggers #2, #5, #8, #11 … are *eligible* (they still pass caps and cooldowns). With `reset: after_show`, `start_after` delays only the first ad; after each shown ad the count restarts, so it becomes "every 3rd trigger after the last ad".

### Placements — rewarded
| Key | Default | Meaning |
|---|---|---|
| `reward_if_unavailable` | `true` | If no ad can be shown (no fill, disabled, premium, consent, offline…), still call `onReward` once (before `onDone`) so the user isn't punished. Also applies to unknown placements and before `init`. |
| `load_timeout_ms` | `0` | As above. |

Rewarded is user-initiated: no counters, no grace period, no caps; it ignores `fullscreen.cooldown_sec` but respects the one-at-a-time lock. Rewarded interstitial is an interstitial with a bonus: counters, grace, caps and cooldowns apply, and it never rewards without being watched.

### Placements — banner
| Key | Default | Range | Meaning |
|---|---|---|---|
| `size` | `adaptive_anchored` | `adaptive_anchored` · `banner_320x50` · `medium_rectangle` | Adaptive uses the container's width. Meta does not bid on adaptive banners: use `banner_320x50` or `medium_rectangle` where Meta demand matters. |
| `collapsible` | `off` | `off` · `top` · `bottom` | Google's collapsible banner (`top` for a banner at the top of the screen, `bottom` at the bottom). |
| `reserve_space` | `true` | | Keep the banner's height while waiting for consent / SDK / the load (no layout jump). On no fill, ads off, premium, a disabled placement or withdrawn consent the container collapses to 0 (GONE): never an empty box. |

### Placements — native
| Key | Default | Range | Meaning |
|---|---|---|---|
| `template` | (code's) | `small` · `medium` · a key of `AdKitOptions.nativeLayouts` | Absent = the template the code passes to `bindNative` (default `medium`; `AdKitNativeList.bind` defaults to `small`). A `customLayout` passed in code always wins. |
| `pool_size` | `1` | 1–5 | Ads kept ready for the unit (the largest `pool_size` among the unit's enabled native placements). |

---

## 4. Decision order (the Gatekeeper)

For a full-screen placement trigger (`showInterstitial` / `showRewarded` / `showRewardedInterstitial`), stop at the first failing check, call `onDone` immediately and log `adkit_skip` with the reason:

1. Consent allows ads → else `CONSENT`
2. `ads_enabled`, app version allowed → else `DISABLED`
3. Not premium → else `PREMIUM`
4. Placement known, enabled, a full-screen format matching the call, format enabled → else `DISABLED`
5. *(not rewarded)* New-user grace passed → else `GRACE`
6. *(not rewarded)* Counter: increment, then eligible per `start_after` / `show_every` → else `COUNTER`
7. *(not rewarded)* Placement cooldown, then global full-screen cooldown → else `COOLDOWN`
8. *(not rewarded)* Session and daily caps → else `CAP`
9. No other full-screen ad showing, Activity resumed and not finishing → else `BUSY`
10. A ready, unexpired ad, or `load_timeout_ms` > 0 → else `NOT_READY` (loading starts if `preload` ≠ `off`). While waiting: timeout → `NOT_READY`; app backgrounded or Activity destroyed → `BUSY`.
11. Show → `onDone` after it closes (or after "failed to show", or after a 15 s watchdog if the SDK reports neither).

App open (cold start in `runSplash`, or a return to the foreground) has its own chain: consent → `ads_enabled` / version → `app_open.enabled` and `formats.app_open` → premium → grace → not an excluded screen → not suppressed (`suppressNextAppOpen`) → resume: `on_resume` and `min_background_sec` / cold start: `on_cold_start` → app-open cooldown → `skip_after_fullscreen_sec` → caps → not busy, Activity resumed → ready ad → show.

Banners and natives have no counters: they show when ads are on, not premium, the placement and format are enabled and consent allows requests.

---

## 5. Caching, preloading and show rate

- **One cache per unit key**, not per placement. Full-screen units hold 1 ad; native units hold a pool (§3 `pool_size`). Banners are not cached: each bound container loads its own banner (AdMob refreshes it per the unit's refresh setting).
- **Waterfall:** a load tries the unit's IDs in order (high floor → … → all prices); first fill wins; the filled index is recorded (`adkit_loaded`, debug panel). Each ID gets up to 60 s.
- **Retry:** exponential backoff per `retry.*` per unit; a trigger never cuts a backoff short; it only restarts a unit whose attempts are exhausted.
- **Expiry:** app open ads older than 4 h and interstitial / rewarded / rewarded interstitial / native ads older than 1 h are discarded, then reloaded.
- **Reload after show/dismiss** when `preload` ≠ `off`.
- **Don't load what can't show:** no loading without consent, while ads are off, premium, the placement or format is disabled, or (interstitial, rewarded interstitial, app open) today's cap is reached. Unused loads lower the show rate.
- **Premium on:** release every loaded ad and native pool, cancel loads, hide banners and natives immediately. A full-screen ad already on screen stays until the user closes it.

---

## 6. Analytics (Firebase Analytics)

Sent only when the host has Firebase; otherwise logged to logcat (with `logging = true`) and dropped.

| Event | Level | Params |
|---|---|---|
| `adkit_request` | verbose | `unit`, `format`, `attempt` |
| `adkit_loaded` | verbose | `unit`, `format`, `waterfall_index`, `latency_ms` |
| `adkit_failed` | verbose | `unit`, `format`, `error_code`, `attempt` |
| `adkit_show` | basic | `placement`, `format`, `unit` (full-screen ads) |
| `ad_impression` | basic | Firebase's standard revenue event, from the SDK's paid-event callback: `ad_platform` (`AdMob`), `ad_source` (the mediation network that served it), `ad_format`, `ad_unit_name` (AdKit unit key), `value` (micros ÷ 1 000 000), `currency` |
| `adkit_click` | basic | `placement`, `format` |
| `adkit_skip` | basic | `placement`, `reason` (`CONSENT`, `DISABLED`, `PREMIUM`, `GRACE`, `COUNTER`, `COOLDOWN`, `CAP`, `BUSY`, `NOT_READY`) |
| `adkit_config_error` | basic | `reason` |

`off` sends nothing. Show rate per placement = `adkit_show` ÷ (`adkit_show` + `adkit_skip` with `NOT_READY`). Names ≤ 40 characters, string values ≤ 100, ≤ 25 params per event. Don't also link AdMob to Firebase for automatic `ad_impression`, or revenue is counted twice.

---

## 7. Policy guardrails (fixed in code, not configurable)

- Consent before any request (preloads included); privacy options reachable from the host's Settings (`isPrivacyOptionsRequired` / `showPrivacyOptions`). Withdrawn consent clears the cache and destroys live banners and natives.
- One full-screen ad at a time; only on a resumed, non-finishing Activity.
- App open never over another full-screen ad, never on an excluded screen, never right after the user returns from a picker/share/billing flow the app started (`suppressNextAppOpen`).
- Test ads (Google test units, Meta test mode) in debuggable builds, always.
- Native templates always show the AdChoices icon and an "Ad" badge, and keep required assets visible.
- Rewarded never shows without the user choosing it.
- Every completion callback fires exactly once; AdKit never throws into the host.

---

## 8. Suggested starting values for a utility app (PDF)

| Setting | Start at | Tune with |
|---|---|---|
| New-user grace | 1 session | A/B 0 vs 1 vs 2 sessions on day-7 retention |
| Interstitial | `start_after 1`, `show_every 3`, `reset daily` | A/B every 3rd vs 5th on revenue per user and retention |
| Full-screen cooldown | 45 s | |
| Caps | 6 per session, 20 per day | |
| App open | resume after 30 s in background, cooldown 60 s | |
| Banner | anchored adaptive on main screens | try `banner_320x50` to let Meta bid and compare eCPM |
| Native | medium template, every 8th list item | |
