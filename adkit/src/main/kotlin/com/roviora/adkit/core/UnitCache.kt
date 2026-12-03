package com.roviora.adkit.core

import android.os.SystemClock
import com.google.android.libraries.ads.mobile.sdk.common.Ad
import com.roviora.adkit.AdFormat
import com.roviora.adkit.AdKitDebugApi
import com.roviora.adkit.AdKitEvent
import com.roviora.adkit.UnitCacheInfo
import com.roviora.adkit.config.RetryConfig
import com.roviora.adkit.util.Logger
import com.roviora.adkit.util.guard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** What the cache needs from the engine. All callbacks are invoked on the main thread. */
internal interface CachePolicy {
    /** Null when loading [unit] is allowed now, else why not (consent, premium, ads off, daily cap…). */
    fun blockReason(unit: String, format: AdFormat): String?
    fun waterfall(unit: String, format: AdFormat): List<String>
    fun retry(): RetryConfig
    /** Keep the unit loaded after a show / expiry (preload ≠ off; lazy only once triggered). */
    fun keepWarm(unit: String, triggered: Boolean): Boolean
    suspend fun awaitSdkReady(): Boolean
    fun emit(event: AdKitEvent)
}

/**
 * One cache per unit key, holding one full-screen ad. Main-thread confined: every method must be
 * called on the main thread (the engine's scope is Main); SDK load calls happen on IO.
 */
internal class UnitCache(
    private val scope: CoroutineScope,
    private val policy: CachePolicy,
    val expiry: ExpiryPolicy,
) {
    private class Slot(val unit: String, val format: AdFormat) {
        var ad: Ad? = null
        var loadedAt = 0L
        var waterfallIndex: Int? = null
        var adUnitId: String? = null
        var loadJob: Job? = null
        var retryJob: Job? = null
        var expiryJob: Job? = null
        var attempt = 0
        var retryAt = 0L
        var exhausted = false
        var expired = false
        var triggered = false
        var lastError: String? = null
        val version = MutableStateFlow(0)
        fun bump() { version.value++ }
    }

    private val slots = LinkedHashMap<String, Slot>()

    private fun now() = SystemClock.elapsedRealtime()

    private fun slot(unit: String, format: AdFormat): Slot {
        val existing = slots[unit]
        if (existing != null) {
            if (existing.format != format) Logger.e("Unit key '$unit' used for ${existing.format.key} and ${format.key}: keep one format per unit key")
            return existing
        }
        return Slot(unit, format).also { slots[unit] = it }
    }

    private fun isExpired(s: Slot) = s.ad != null && now() - s.loadedAt > expiry.maxAgeMs(s.format)

    /** True when an unexpired ad is ready. Expired ads are discarded here (and reloaded if kept warm). */
    fun isReady(unit: String): Boolean {
        val s = slots[unit] ?: return false
        if (isExpired(s)) expire(s)
        return s.ad != null
    }

    /**
     * Makes sure [unit] is loaded or loading. [trigger] = a placement was triggered (lazy preload
     * starts here; a unit whose retries were exhausted gets a fresh run, one in backoff does not).
     */
    fun ensure(unit: String, format: AdFormat, trigger: Boolean) {
        val s = slot(unit, format)
        if (trigger) s.triggered = true
        if (isReady(unit)) return
        if (s.loadJob != null) return
        // Backing off: the scheduled retry keeps its pace even if the user triggers (no tight loops).
        if (s.retryJob != null) return
        if (s.exhausted) {
            if (!trigger) return // retries exhausted: wait for the next trigger or session
            s.exhausted = false
            s.attempt = 0
        }
        policy.blockReason(unit, format)?.let {
            s.lastError = "blocked: $it"
            s.bump()
            return
        }
        startLoad(s)
    }

    private fun startLoad(s: Slot) {
        // Plain Main (not immediate): the job must be assigned before its body can finish.
        s.loadJob = scope.launch(Dispatchers.Main) {
            try {
                if (!policy.awaitSdkReady()) {
                    s.lastError = "SDK not initialised"
                    return@launch
                }
                policy.blockReason(s.unit, s.format)?.let { s.lastError = "blocked: $it"; return@launch }
                val fmt = FullscreenFormat.of(s.format) ?: return@launch
                val ids = policy.waterfall(s.unit, s.format)
                policy.emit(AdKitEvent.LoadStarted(s.unit, s.format, s.attempt + 1))
                s.expired = false
                s.bump()
                val started = now()
                when (val r = WaterfallLoader.load(fmt, ids, s.unit)) {
                    is WaterfallLoader.Result.Filled -> onFilled(s, r, now() - started)
                    is WaterfallLoader.Result.Empty -> onEmpty(s, r.error)
                }
            } finally {
                s.loadJob = null
                s.bump()
            }
        }
        s.bump()
    }

    private fun onFilled(s: Slot, r: WaterfallLoader.Result.Filled, latency: Long) {
        // Premium / kill switch may have flipped while the request was in flight.
        policy.blockReason(s.unit, s.format)?.let {
            guard("destroy ad") { r.ad.destroy() }
            s.lastError = "discarded on arrival: $it"
            return
        }
        s.ad = r.ad
        s.loadedAt = now()
        s.waterfallIndex = r.index
        s.adUnitId = r.adUnitId
        s.attempt = 0
        s.lastError = null
        s.expiryJob?.cancel()
        s.expiryJob = scope.launch {
            delay(expiry.maxAgeMs(s.format) + 50)
            s.expiryJob = null
            if (isExpired(s)) expire(s)
        }
        Logger.i("${s.unit} loaded from waterfall[${r.index}] in ${latency}ms")
        policy.emit(AdKitEvent.Loaded(s.unit, s.format, r.index, latency))
    }

    private fun onEmpty(s: Slot, error: String) {
        s.attempt++
        s.lastError = error
        val retry = policy.retry()
        val maxAttempts = retry.maxAttempts.coerceAtLeast(1)
        var retryIn: Long? = null
        if (s.attempt < maxAttempts) {
            val exp = (s.attempt - 1).coerceIn(0, 20)
            retryIn = (retry.baseDelayMs shl exp).coerceAtMost(retry.maxDelayMs)
            s.retryAt = now() + retryIn
            s.retryJob = scope.launch {
                delay(retryIn)
                s.retryJob = null
                ensure(s.unit, s.format, trigger = false)
            }
        } else {
            s.exhausted = true // stop until the next trigger or session
        }
        Logger.w("${s.unit} load failed (attempt ${s.attempt}/$maxAttempts): $error${retryIn?.let { ", retry in ${it}ms" } ?: ", giving up"}")
        policy.emit(AdKitEvent.LoadFailed(s.unit, s.format, error, s.attempt, retryIn))
    }

    private fun expire(s: Slot) {
        val ad = s.ad ?: return
        s.ad = null
        s.expired = true
        s.expiryJob?.cancel(); s.expiryJob = null
        guard("destroy expired ad") { ad.destroy() }
        Logger.i("${s.unit} expired after ${(now() - s.loadedAt) / 1000}s: discarded")
        policy.emit(AdKitEvent.Expired(s.unit, s.format))
        s.bump()
        if (policy.keepWarm(s.unit, s.triggered)) ensure(s.unit, s.format, trigger = false)
    }

    /** Removes the ready ad for showing. The caller owns (and destroys) it. */
    fun take(unit: String): Ad? {
        if (!isReady(unit)) return null
        val s = slots[unit] ?: return null
        val ad = s.ad
        s.ad = null
        s.expiryJob?.cancel(); s.expiryJob = null
        s.bump()
        return ad
    }

    /** After a show (or failed show): reload when the unit is kept warm. */
    fun afterShow(unit: String) {
        val s = slots[unit] ?: return
        if (policy.keepWarm(unit, s.triggered)) ensure(unit, s.format, trigger = false)
    }

    /** Suspends until [unit] has a ready ad. Cancel to stop waiting. */
    suspend fun awaitReady(unit: String) {
        val s = slots[unit] ?: awaitCancellation()
        s.version.first { isReady(unit) }
    }

    /** Units the cache knows about whose ad should be (re)loaded now. */
    fun knownUnits(): List<Pair<String, AdFormat>> = slots.values.map { it.unit to it.format }

    fun isTriggered(unit: String) = slots[unit]?.triggered == true

    /** Premium on / ads off: destroy every ad, cancel loads and retries. Trigger history is kept. */
    fun clearAll(reason: String) {
        if (slots.values.none { it.ad != null || it.loadJob != null || it.retryJob != null }) return
        Logger.i("Cache cleared: $reason")
        slots.values.forEach { s ->
            s.loadJob?.cancel(); s.loadJob = null
            s.retryJob?.cancel(); s.retryJob = null
            s.expiryJob?.cancel(); s.expiryJob = null
            s.ad?.let { guard("destroy ad") { it.destroy() } }
            s.ad = null
            s.attempt = 0
            s.exhausted = false
            s.lastError = "cleared: $reason"
            s.bump()
        }
    }

    /** New session: exhausted units may try again. [cancelBackoff] also drops scheduled retries (debug). */
    fun resetRetries(cancelBackoff: Boolean = false) {
        slots.values.forEach { s ->
            if (cancelBackoff) { s.retryJob?.cancel(); s.retryJob = null }
            if (s.exhausted || cancelBackoff) { s.exhausted = false; s.attempt = 0 }
        }
    }

    /** Debug: discard every loaded ad (e.g. after switching to "simulate no fill"). */
    fun discardAll() {
        slots.values.forEach { s ->
            s.ad?.let { guard("destroy ad") { it.destroy() } }
            s.ad = null
            s.expiryJob?.cancel(); s.expiryJob = null
            s.bump()
        }
    }

    /** Re-arms expiry timers (after the debug expiry changes). */
    fun rescheduleExpiry() {
        slots.values.filter { it.ad != null }.forEach { s ->
            s.expiryJob?.cancel()
            val left = (s.loadedAt + expiry.maxAgeMs(s.format) - now()).coerceAtLeast(0)
            s.expiryJob = scope.launch {
                delay(left + 50)
                s.expiryJob = null
                if (isExpired(s)) expire(s)
            }
        }
    }

    @OptIn(AdKitDebugApi::class)
    fun snapshot(): List<UnitCacheInfo> = slots.values.map { s ->
        val expiredNow = isExpired(s)
        val state = when {
            s.ad != null && expiredNow -> "EXPIRED"
            s.ad != null -> "READY"
            s.loadJob != null -> "LOADING"
            s.retryJob != null -> "BACKOFF"
            s.exhausted -> "FAILED"
            s.lastError?.startsWith("blocked") == true -> "BLOCKED"
            s.expired -> "EXPIRED"
            else -> "EMPTY"
        }
        UnitCacheInfo(
            unit = s.unit,
            format = s.format,
            state = state,
            ageMs = if (s.ad != null) now() - s.loadedAt else null,
            waterfallIndex = if (s.ad != null) s.waterfallIndex else null,
            adUnitId = if (s.ad != null) s.adUnitId else null,
            attempt = s.attempt,
            retryInMs = if (s.retryJob != null) (s.retryAt - now()).coerceAtLeast(0) else null,
            lastError = s.lastError,
        )
    }
}
