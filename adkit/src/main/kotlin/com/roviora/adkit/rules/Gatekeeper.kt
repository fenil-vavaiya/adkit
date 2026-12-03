package com.roviora.adkit.rules

import com.roviora.adkit.AdFormat
import com.roviora.adkit.SkipReason
import com.roviora.adkit.config.AdKitConfig
import com.roviora.adkit.config.CounterReset
import com.roviora.adkit.util.Clock
import com.roviora.adkit.util.dayKey

/** Runtime facts the Gatekeeper cannot know by itself. */
internal data class GateContext(
    val consentAllowed: Boolean,
    val premium: Boolean,
    val appVersionCode: Long,
    val busy: Boolean,
    val activityResumed: Boolean,
    val adReady: Boolean,
)

/** SHOW (reason == null) or SKIP(reason). [counter] is the trigger count when step 6 was reached. */
internal data class GateResult(
    val reason: SkipReason?,
    val detail: String,
    val format: AdFormat?,
    val counter: Int? = null,
) {
    val show: Boolean get() = reason == null
    override fun toString(): String = if (show) "SHOW" else "SKIP($reason)"
}

/** CONFIG.md §4, exactly. Pure logic over [Clock] and the stores, so the Simulator can fast-forward. */
internal class Gatekeeper(
    private val clock: Clock,
    val sessions: SessionTracker,
    val counters: CounterStore,
    val caps: CapStore,
) {

    fun evaluate(placementName: String, config: AdKitConfig, ctx: GateContext): GateResult {
        val p = config.placements[placementName]
        val format = p?.format
        fun skip(reason: SkipReason, detail: String, counter: Int? = null) = GateResult(reason, detail, format, counter)

        // 1. consent
        if (!ctx.consentAllowed) return skip(SkipReason.CONSENT, "consent does not allow ad requests")
        // 2. kill switch, app version
        if (!config.adsEnabled) return skip(SkipReason.DISABLED, "ads_enabled = false")
        if (!config.isVersionAllowed(ctx.appVersionCode)) return skip(SkipReason.DISABLED, "app version ${ctx.appVersionCode} disabled")
        // 3. premium
        if (ctx.premium) return skip(SkipReason.PREMIUM, "premium user")
        // 4. format + placement
        if (p == null) return skip(SkipReason.DISABLED, "unknown placement")
        if (!p.enabled) return skip(SkipReason.DISABLED, "placement disabled")
        if (format == null || !format.isFullScreen || format == AdFormat.APP_OPEN) return skip(SkipReason.DISABLED, "not a full-screen placement")
        if (!config.formatEnabled(format)) return skip(SkipReason.DISABLED, "format ${format.key} disabled")

        val userChosen = format == AdFormat.REWARDED
        val now = clock.now()
        var counter: Int? = null
        if (!userChosen) {
            // 5. new-user grace
            graceDetail(config, now)?.let { return skip(SkipReason.GRACE, it) }
            // 6. counter
            val n = counters.incrementAndGet(placementName, p.reset, sessions.sessionNumber, clock.dayKey(now))
            counter = n
            // after_show (CONFIG.md §3): once an ad was shown the count restarts and the next ad is
            // "every show_every-th trigger after the last ad"; start_after only delays the first one.
            val eligible = if (p.reset == CounterReset.AFTER_SHOW && counters.hasShown(placementName)) {
                n % p.showEvery == 0
            } else {
                n > p.startAfter && (n - p.startAfter - 1) % p.showEvery == 0
            }
            if (!eligible) return skip(SkipReason.COUNTER, "trigger #$n (start_after ${p.startAfter}, show_every ${p.showEvery})", n)
            // 7. cooldowns
            val sincePlacement = now - caps.lastPlacementShow(placementName)
            if (p.cooldownSec > 0 && sincePlacement < p.cooldownSec * 1000L) {
                return skip(SkipReason.COOLDOWN, "placement cooldown ${remaining(p.cooldownSec, sincePlacement)}s left", n)
            }
            val sinceFs = now - caps.lastFullscreenShow()
            if (config.fullscreen.cooldownSec > 0 && sinceFs < config.fullscreen.cooldownSec * 1000L) {
                return skip(SkipReason.COOLDOWN, "global cooldown ${remaining(config.fullscreen.cooldownSec, sinceFs)}s left", n)
            }
            // 8. caps
            capDetail(config, now)?.let { return skip(SkipReason.CAP, it, n) }
        }
        // 9. one at a time, resumed Activity
        if (ctx.busy) return skip(SkipReason.BUSY, "another full-screen ad is showing", counter)
        if (!ctx.activityResumed) return skip(SkipReason.BUSY, "activity not resumed", counter)
        // 10. ready ad
        if (!ctx.adReady) return skip(SkipReason.NOT_READY, "no ready ad", counter)
        // 11. show
        return GateResult(null, if (counter != null) "trigger #$counter" else "user-chosen", format, counter)
    }

    /**
     * App open chain: consent → enabled/premium/grace → excluded screen → suppressed →
     * background time → cooldowns → caps → busy → ready.
     * [backgroundMillis] null = cold start (no background requirement).
     */
    fun evaluateAppOpen(
        config: AdKitConfig,
        ctx: GateContext,
        screen: String?,
        suppressed: Boolean,
        backgroundMillis: Long?,
    ): GateResult {
        val ao = config.appOpen
        fun skip(reason: SkipReason, detail: String) = GateResult(reason, detail, AdFormat.APP_OPEN)
        if (!ctx.consentAllowed) return skip(SkipReason.CONSENT, "consent does not allow ad requests")
        if (!config.adsEnabled || !config.isVersionAllowed(ctx.appVersionCode)) return skip(SkipReason.DISABLED, "ads off for this app/version")
        if (!ao.enabled || !config.formatEnabled(AdFormat.APP_OPEN)) return skip(SkipReason.DISABLED, "app open disabled")
        if (ctx.premium) return skip(SkipReason.PREMIUM, "premium user")
        val now = clock.now()
        graceDetail(config, now)?.let { return skip(SkipReason.GRACE, it) }
        if (screen != null && screen in ao.excludedScreens) return skip(SkipReason.DISABLED, "excluded screen $screen")
        if (suppressed) return skip(SkipReason.DISABLED, "suppressed by suppressNextAppOpen()")
        if (backgroundMillis != null) {
            if (!ao.onResume) return skip(SkipReason.DISABLED, "on_resume = false")
            if (backgroundMillis < ao.minBackgroundSec * 1000L) return skip(SkipReason.COOLDOWN, "only ${backgroundMillis / 1000}s in background")
        } else if (!ao.onColdStart) return skip(SkipReason.DISABLED, "on_cold_start = false")
        val sinceAo = now - caps.lastAppOpenShow()
        if (ao.cooldownSec > 0 && sinceAo < ao.cooldownSec * 1000L) return skip(SkipReason.COOLDOWN, "app open cooldown ${remaining(ao.cooldownSec, sinceAo)}s left")
        val sinceClose = now - caps.lastFullscreenClose()
        if (ao.skipAfterFullscreenSec > 0 && sinceClose < ao.skipAfterFullscreenSec * 1000L) {
            return skip(SkipReason.COOLDOWN, "full-screen ad closed ${sinceClose / 1000}s ago")
        }
        capDetail(config, now)?.let { return skip(SkipReason.CAP, it) }
        if (ctx.busy) return skip(SkipReason.BUSY, "another full-screen ad is showing")
        if (!ctx.activityResumed) return skip(SkipReason.BUSY, "activity not resumed")
        if (!ctx.adReady) return skip(SkipReason.NOT_READY, "no ready app open ad")
        return GateResult(null, "app open", AdFormat.APP_OPEN)
    }

    /** Call when an ad was actually shown. */
    fun recordShown(placementName: String, format: AdFormat, config: AdKitConfig) {
        val now = clock.now()
        caps.recordShow(placementName, format, format == AdFormat.REWARDED, now, sessions.sessionNumber, clock.dayKey(now))
        if (config.placements[placementName]?.reset == CounterReset.AFTER_SHOW) counters.resetAfterShow(placementName)
    }

    fun recordClosed() = caps.recordFullscreenClosed(clock.now())

    /** True when today's or this session's full-screen cap is reached (used to avoid useless loads). */
    fun isCapped(config: AdKitConfig): Boolean = capDetail(config, clock.now()) != null

    fun sessionShows(): Int = caps.sessionShows(sessions.sessionNumber)
    fun dayShows(): Int = caps.dayShows(clock.dayKey())

    /** Human-readable counters, caps and cooldowns, for the debug panel. */
    fun statusLines(config: AdKitConfig): List<String> {
        val now = clock.now()
        val fs = config.fullscreen
        val lines = mutableListOf<String>()
        lines += "session ${sessions.sessionNumber} · grace: ${graceDetail(config, now) ?: "passed"}"
        lines += "full-screen shows: session ${sessionShows()}/${fs.maxPerSession} · today ${dayShows()}/${fs.maxPerDay}"
        lines += "global cooldown: ${cooldownText(fs.cooldownSec, caps.lastFullscreenShow(), now)}"
        val ao = config.appOpen
        lines += "app open: cooldown ${cooldownText(ao.cooldownSec, caps.lastAppOpenShow(), now)} · " +
            "after full-screen ${cooldownText(ao.skipAfterFullscreenSec, caps.lastFullscreenClose(), now)}"
        config.placements.values.sortedBy { it.name }.forEach { p ->
            val f = p.format
            lines += when {
                f == null -> "${p.name}: no format"
                !f.isFullScreen -> "${p.name} (${f.key}): ${if (p.enabled) "enabled" else "disabled"} · unit ${p.unit}"
                f == AdFormat.REWARDED -> "${p.name} (rewarded): ${if (p.enabled) "enabled" else "disabled"} · last shown ${ago(caps.lastPlacementShow(p.name), now)}"
                else -> {
                    val n = counters.current(p.name, p.reset, sessions.sessionNumber, clock.dayKey(now))
                    "${p.name} (${f.key}): count $n (start_after ${p.startAfter}, show_every ${p.showEvery}, reset ${p.reset.key}) · " +
                        "cooldown ${cooldownText(p.cooldownSec, caps.lastPlacementShow(p.name), now)} · last shown ${ago(caps.lastPlacementShow(p.name), now)}"
                }
            }
        }
        return lines
    }

    /** Debug panel "Reset counters": trigger counters, caps and cooldowns. */
    fun resetCounters() {
        counters.clearAll()
        caps.clearAll()
    }

    private fun cooldownText(sec: Int, last: Long, now: Long): String {
        if (sec <= 0 || last <= 0) return "ready"
        val left = remaining(sec, now - last)
        return if (left > 0) "${left}s left" else "ready"
    }

    private fun ago(last: Long, now: Long): String = if (last <= 0) "never" else "${(now - last) / 1000}s ago"

    private fun graceDetail(config: AdKitConfig, now: Long): String? {
        val g = config.newUser
        val session = sessions.sessionNumber
        if (session <= g.graceSessions) return "session $session of grace ${g.graceSessions}"
        val minutes = (now - sessions.firstOpenMillis) / 60_000L
        if (minutes < g.graceMinutes) return "$minutes min since first open (grace ${g.graceMinutes})"
        return null
    }

    private fun capDetail(config: AdKitConfig, now: Long): String? {
        val s = caps.sessionShows(sessions.sessionNumber)
        if (s >= config.fullscreen.maxPerSession) return "session cap $s/${config.fullscreen.maxPerSession}"
        val d = caps.dayShows(clock.dayKey(now))
        if (d >= config.fullscreen.maxPerDay) return "daily cap $d/${config.fullscreen.maxPerDay}"
        return null
    }

    private fun remaining(cooldownSec: Int, elapsedMs: Long) = ((cooldownSec * 1000L - elapsedMs) + 999) / 1000
}
