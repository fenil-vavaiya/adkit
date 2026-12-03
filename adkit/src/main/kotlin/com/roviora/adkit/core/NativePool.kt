package com.roviora.adkit.core

import android.os.SystemClock
import com.google.android.libraries.ads.mobile.sdk.common.AdChoicesPlacement
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoader
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoaderCallback
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdRequest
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** What the native pool needs from the engine. Called on the main thread. */
internal interface NativePolicy {
    fun blockReason(unit: String): String?
    fun waterfall(unit: String): List<String>
    /** How many ads to keep ready: the largest `pool_size` among enabled native placements of the unit. */
    fun capacity(unit: String): Int
    fun retry(): RetryConfig
    suspend fun awaitSdkReady(): Boolean
    fun emit(event: AdKitEvent)
}

/**
 * One pool of ready native ads per unit key (CONFIG.md §5: native units hold `pool_size`).
 * Loads one ad at a time through the waterfall (Google: no multi-ad loads with mediation),
 * backs off on failure, drops ads older than 1 h. Main-thread confined.
 */
internal class NativePool(private val scope: CoroutineScope, private val policy: NativePolicy, private val expiry: ExpiryPolicy) {

    class Entry(val ad: NativeAd, val loadedAt: Long, val waterfallIndex: Int, val adUnitId: String)

    private class Pool(val unit: String) {
        val ads = ArrayDeque<Entry>()
        var job: Job? = null
        var attempt = 0
        var retryAt = 0L
        var exhausted = false
        var lastError: String? = null
        val version = MutableStateFlow(0)
        fun bump() { version.value++ }
    }

    private val pools = LinkedHashMap<String, Pool>()
    private fun now() = SystemClock.elapsedRealtime()
    private fun pool(unit: String) = pools.getOrPut(unit) { Pool(unit) }

    /** Fills [unit] up to its capacity. [trigger] restarts a unit whose retries were exhausted. */
    fun ensure(unit: String, trigger: Boolean) {
        val p = pool(unit)
        prune(p)
        if (p.job != null) return
        if (p.exhausted) {
            if (!trigger) return
            p.exhausted = false
            p.attempt = 0
        }
        if (p.ads.size >= policy.capacity(unit)) return
        policy.blockReason(unit)?.let { p.lastError = "blocked: $it"; p.bump(); return }
        // Plain Main (not immediate): the job must be assigned before its body can finish.
        p.job = scope.launch(Dispatchers.Main) {
            try { fill(p) } finally { p.job = null; p.bump() }
        }
        p.bump()
    }

    private suspend fun fill(p: Pool) {
        if (!policy.awaitSdkReady()) { p.lastError = "SDK not initialised"; return }
        while (p.ads.size < policy.capacity(p.unit)) {
            policy.blockReason(p.unit)?.let { p.lastError = "blocked: $it"; return }
            val ids = policy.waterfall(p.unit)
            policy.emit(AdKitEvent.LoadStarted(p.unit, AdFormat.NATIVE, p.attempt + 1))
            p.bump()
            val started = now()
            when (val r = WaterfallLoader.load(ids, p.unit) { id -> loadOne(id) }) {
                is WaterfallLoader.Result.Filled -> {
                    val ad = r.ad as NativeAd
                    if (policy.blockReason(p.unit) != null) { guard("destroy native") { ad.destroy() }; return }
                    p.ads.addLast(Entry(ad, now(), r.index, r.adUnitId))
                    p.attempt = 0
                    p.lastError = null
                    Logger.d("${p.unit} native loaded from waterfall[${r.index}] (${p.ads.size}/${policy.capacity(p.unit)})")
                    policy.emit(AdKitEvent.Loaded(p.unit, AdFormat.NATIVE, r.index, now() - started))
                    p.bump()
                }
                is WaterfallLoader.Result.Empty -> {
                    p.attempt++
                    p.lastError = r.error
                    val retry = policy.retry()
                    val max = retry.maxAttempts.coerceAtLeast(1)
                    if (p.attempt >= max) {
                        p.exhausted = true
                        Logger.w("${p.unit} native load failed $max times: waiting for the next trigger or session")
                        policy.emit(AdKitEvent.LoadFailed(p.unit, AdFormat.NATIVE, r.error, p.attempt, null))
                        return
                    }
                    val wait = (retry.baseDelayMs shl (p.attempt - 1).coerceAtMost(20)).coerceAtMost(retry.maxDelayMs)
                    policy.emit(AdKitEvent.LoadFailed(p.unit, AdFormat.NATIVE, r.error, p.attempt, wait))
                    p.retryAt = now() + wait
                    p.bump()
                    delay(wait)
                    p.retryAt = 0
                }
            }
        }
    }

    private suspend fun loadOne(adUnitId: String): LoadOutcome = suspendCancellableCoroutine { cont ->
        try {
            val request = NativeAdRequest.Builder(adUnitId, listOf(NativeAd.NativeAdType.NATIVE))
                .setAdChoicesPlacement(AdChoicesPlacement.TOP_RIGHT)
                .build()
            NativeAdLoader.load(request, object : NativeAdLoaderCallback {
                override fun onNativeAdLoaded(nativeAd: NativeAd) {
                    if (cont.isActive) cont.resume(LoadOutcome.Loaded(nativeAd)) else guard("destroy late native") { nativeAd.destroy() }
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    if (cont.isActive) cont.resume(LoadOutcome.Failed("${adError.code}: ${adError.message}", adError.code == LoadAdError.ErrorCode.NO_FILL))
                }
            })
        } catch (t: Throwable) {
            if (cont.isActive) cont.resume(LoadOutcome.Failed("load threw: ${t.message ?: t.javaClass.simpleName}", false))
        }
    }

    private fun prune(p: Pool) {
        val maxAge = expiry.maxAgeMs(AdFormat.NATIVE)
        val it = p.ads.iterator()
        var dropped = false
        while (it.hasNext()) {
            val e = it.next()
            if (now() - e.loadedAt > maxAge) {
                guard("destroy expired native") { e.ad.destroy() }
                it.remove()
                dropped = true
                policy.emit(AdKitEvent.Expired(p.unit, AdFormat.NATIVE))
            }
        }
        if (dropped) p.bump()
    }

    /** Takes the oldest fresh ad (the caller owns and destroys it) and starts a refill. */
    fun take(unit: String): Entry? {
        val p = pools[unit] ?: return null
        prune(p)
        val e = p.ads.removeFirstOrNull()
        p.bump()
        ensure(unit, trigger = false)
        return e
    }

    /** Suspends until [unit] has an ad, then takes it. Cancel to stop waiting. */
    suspend fun awaitTake(unit: String): Entry {
        val p = pool(unit)
        while (true) {
            take(unit)?.let { return it }
            ensure(unit, trigger = true)
            p.version.first { p.ads.isNotEmpty() }
        }
    }

    fun clearAll(reason: String) {
        var any = false
        pools.values.forEach { p ->
            p.job?.cancel(); p.job = null
            p.ads.forEach { guard("destroy native") { it.ad.destroy() }; any = true }
            p.ads.clear()
            p.bump()
        }
        if (any) Logger.i("Native pools cleared: $reason")
    }

    fun resetRetries(cancelBackoff: Boolean = false) {
        pools.values.forEach { p ->
            if (cancelBackoff && p.retryAt > 0) { p.job?.cancel(); p.job = null; p.retryAt = 0 }
            if (p.exhausted || cancelBackoff) { p.exhausted = false; p.attempt = 0 }
        }
    }

    fun knownUnits(): Set<String> = pools.keys

    @OptIn(AdKitDebugApi::class)
    fun snapshot(): List<UnitCacheInfo> = pools.values.map { p ->
        val first = p.ads.firstOrNull()
        val state = when {
            p.ads.isNotEmpty() -> "READY ${p.ads.size}/${policy.capacity(p.unit)}"
            p.retryAt > 0 -> "BACKOFF"
            p.job != null -> "LOADING"
            p.exhausted -> "FAILED"
            p.lastError?.startsWith("blocked") == true -> "BLOCKED"
            else -> "EMPTY"
        }
        UnitCacheInfo(
            unit = p.unit, format = AdFormat.NATIVE, state = state,
            ageMs = first?.let { now() - it.loadedAt }, waterfallIndex = first?.waterfallIndex, adUnitId = first?.adUnitId,
            attempt = p.attempt, retryInMs = if (p.retryAt > 0) (p.retryAt - now()).coerceAtLeast(0) else null,
            lastError = p.lastError,
        )
    }
}
