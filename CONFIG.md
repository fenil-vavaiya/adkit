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
- `schema` is an integer; a payload with a higher `schema` than the library understands is still applied for the keys it knows.
- Remote Config: `fetchAndActivate` at init with a bounded wait (see `runSplash`), minimum fetch interval 1 h in release and 0 in debuggable builds (overridable in `AdKitOptions`), plus the **real-time listener** so a kill switch applies within seconds. Counters keep counting across config changes.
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

### Global
| Key | Type / default | Meaning |
|---|---|---|
| `ads_enabled` | bool, `true` | Kill switch. `false` = no requests, no shows, banners/natives hidden. |
| `test_mode` | bool, `false` | Force test ads in release (QA builds). Debuggable builds are always test. |
| `debug_panel` | bool, `false` | Allow `openDebugPanel` in release builds. |
| `min_app_version_code` / `disabled_app_version_codes` | int / int[] | Turn ads off for old or broken versions. |
| `session_timeout_min` | int, `30` | A new session starts on process start or after this long in the background. |
| `new_user.grace_sessions` / `grace_minutes` | int, `1` / `0` | No **full-screen** ads (except user-chosen rewarded) until both are passed. Banners/natives allowed. |
| `formats.<format>` | bool, `true` | Turns a whole format off across placements. |
| `fullscreen.cooldown_sec` | int, `45` | Minimum gap between any two full-screen ads (rewarded the user chose doesn't start the cooldown). |
| `fullscreen.max_per_session` / `max_per_day` | int, `6` / `20` | Caps for interstitial + app open + rewarded interstitial. |
| `fullscreen.loading_overlay_ms` | int, `0` | If > 0, show a short "Loading ad…" overlay before an interstitial. |
| `retry.*` | ints | Exponential backoff after a failed load: base → ×2 → … capped at max delay, stop after max attempts until the next trigger or session. |
| `analytics.level` | `off` · `basic` · `verbose` | `basic` = shown/impression/revenue/click/skip; `verbose` adds request/loaded/failed. |
| `units.<key>` | string[] | Optional remote replacement of a unit key's waterfall (ad unit IDs aren't secret). Overrides `AdKitOptions.units`. |

### App open
| Key | Default | Meaning |
|---|---|---|
| `enabled`, `unit` | `false`, — | |
| `on_cold_start` | `true` | Show during `runSplash` if one loads within `cold_start_timeout_ms`. |
| `cold_start_timeout_ms` | `3500` | Hard limit for the whole splash wait (consent + config + ad). |
| `on_resume` | `true` | Show when the app returns to the foreground… |
| `min_background_sec` | `30` | …only after at least this long in the background. |
| `cooldown_sec` | `60` | Gap between two app open ads. |
| `skip_after_fullscreen_sec` | `30` | No app open right after another full-screen ad closed. |
| `excluded_screens` | `[]` | Activity simple names where app open never shows. |

### Placements — common
| Key | Default | Meaning |
|---|---|---|
| `enabled` | `false` | |
| `format` | — | `interstitial` · `rewarded` · `rewarded_interstitial` · `banner` · `native` |
| `unit` | — | Unit key (shared cache: several placements can use one unit). |
| `preload` | `lazy` | `eager` = load at init (after consent) · `lazy` = start loading on the first trigger, so a later trigger is ready · `off` = never preload. |
| `extras` | `{}` | Free-form values the app reads with `AdKit.placementExtra(...)`. |

### Placements — interstitial / rewarded interstitial
| Key | Default | Meaning |
|---|---|---|
| `start_after` | `0` | Skip the first N triggers. |
| `show_every` | `1` | After that, show on every Nth trigger. |
| `reset` | `session` | When the trigger counter goes back to 0: `never` · `session` · `daily` (local midnight) · `after_show`. |
| `cooldown_sec` | `0` | Placement-level gap, on top of the global one. |
| `load_timeout_ms` | `0` | If > 0 and no ad is ready, wait up to this long for one (with the overlay); `0` = never wait. |

**Counter example:** `start_after: 1, show_every: 3, reset: daily` → in a day, triggers #2, #5, #8, #11 … are *eligible* (they still pass caps and cooldowns). With `reset: after_show`, the count restarts after each shown ad, so it becomes "every 3rd trigger after the last ad".

### Placements — rewarded
| Key | Default | Meaning |
|---|---|---|
| `reward_if_unavailable` | `true` | If no ad can be shown (no fill, disabled, premium), still call `onReward` so the user isn't punished. |
Rewarded is user-initiated: no counters, no grace period; it ignores `fullscreen.cooldown_sec` but respects the one-at-a-time lock.

### Placements — banner
| Key | Default | Meaning |
|---|---|---|
| `size` | `adaptive_anchored` | `adaptive_anchored` (Google demand only — Meta doesn't support adaptive banners) · `banner_320x50` (Meta can compete) · `medium_rectangle`. |
| `collapsible` | `off` | `off` · `top` · `bottom` (Google's collapsible banner). |
| `reserve_space` | `true` | Keep the banner's height reserved while loading (no layout jump); collapse to 0 on no fill or when ads are off. |

### Placements — native
| Key | Default | Meaning |
|---|---|---|
| `template` | `medium` | `small` · `medium`, or the app's own layout following the view-ID contract in README. |
| `pool_size` | `1` | How many native ads to keep ready (for lists). |

---

## 4. Decision order (the Gatekeeper)

For a full-screen placement trigger, stop at the first failing check, call `onDone` immediately and log `adkit_skip` with the reason:

1. Consent allows ads → else `CONSENT`
2. `ads_enabled`, app version allowed → else `DISABLED`
3. Not premium → else `PREMIUM`
4. Format and placement enabled → else `DISABLED`
5. New-user grace passed → else `GRACE`
6. Counter: increment, then eligible per `start_after` / `show_every` → else `COUNTER`
7. Placement cooldown, global full-screen cooldown → else `COOLDOWN`
8. Session and daily caps → else `CAP`
9. No other full-screen ad showing, Activity resumed → else `BUSY`
10. A ready, unexpired ad (or one loads within `load_timeout_ms`) → else `NOT_READY` (and start loading if `preload` ≠ `off`)
11. Show → `onDone` after it closes.

App open uses its own chain: consent → enabled/premium/grace → not excluded screen → not suppressed (`suppressNextAppOpen`) → background time → cooldowns → caps → ready ad → show.

---

## 5. Caching, preloading and show rate

- **One cache per unit key**, not per placement. Full-screen units hold 1 ad; native units hold `pool_size`.
- **Waterfall:** a load tries the unit's IDs in order (high floor → medium → all prices); first fill wins. Record which ID filled.
- **Retry:** exponential backoff per `retry.*`; never tight-loop requests.
- **Expiry:** discard app open ads older than 4 h and interstitial / rewarded ads older than 1 h, then reload.
- **Reload after show/dismiss** when `preload` ≠ `off`.
- **Don't load what can't show:** no loading while ads are off, premium, the placement is disabled, or today's cap is reached. Unused loads lower the show rate.
- **Premium on:** release every loaded ad, cancel loads, hide banners and natives immediately.

---

## 6. Analytics (Firebase Analytics)

| Event | When | Params |
|---|---|---|
| `adkit_request` / `adkit_loaded` / `adkit_failed` | verbose only | unit, format, waterfall index, error code, latency ms |
| `adkit_show` | full-screen ad shown | placement, format, unit |
| `ad_impression` | paid-event callback | Firebase's standard revenue event: `ad_platform`, `ad_source`, `ad_format`, `ad_unit_name`, `value`, `currency` |
| `adkit_click` | click | placement, format |
| `adkit_skip` | gatekeeper said no | placement, reason (`CONSENT`, `DISABLED`, `PREMIUM`, `GRACE`, `COUNTER`, `COOLDOWN`, `CAP`, `BUSY`, `NOT_READY`) |
| `adkit_config_error` | remote config rejected | reason |

Show rate per placement = `adkit_show` ÷ (`adkit_show` + `adkit_skip` with `NOT_READY`). Keep names ≤ 40 characters and params ≤ 25 per event.

---

## 7. Policy guardrails (fixed in code, not configurable)

- Consent before any request; privacy options reachable from the host's Settings.
- One full-screen ad at a time; only on a resumed, non-finishing Activity.
- App open never over another full-screen ad, never on an excluded screen, never right after the user returns from a picker/share/billing flow the app started (`suppressNextAppOpen`).
- Test ads in debuggable builds, always.
- Native templates always show the AdChoices icon and an "Ad" badge, and keep required assets visible.
- Rewarded never shows without the user choosing it.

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
