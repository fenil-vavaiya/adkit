package com.roviora.adkit.core

import com.google.android.libraries.ads.mobile.sdk.common.Ad
import com.roviora.adkit.util.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Tries a unit's ad unit IDs in order (high floor → all prices); the first fill wins. */
internal object WaterfallLoader {
    private const val REQUEST_TIMEOUT_MS = 60_000L

    sealed class Result {
        class Filled(val ad: Ad, val index: Int, val adUnitId: String) : Result()
        class Empty(val error: String) : Result()
    }

    suspend fun load(format: FullscreenFormat, ids: List<String>, label: String): Result =
        load(ids, label) { id -> format.load(id) }

    /** Generic form: [loadOne] requests one ad unit ID (called on IO) and never throws. */
    suspend fun load(ids: List<String>, label: String, loadOne: suspend (String) -> LoadOutcome): Result {
        if (ids.isEmpty()) return Result.Empty("no ad unit IDs for this unit key")
        var lastError = "no fill"
        for ((index, id) in ids.withIndex()) {
            // The SDK call itself is made off the main thread; the callback resumes us.
            val outcome = withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
                withContext(Dispatchers.IO) { loadOne(id) }
            } ?: LoadOutcome.Failed("request timed out after ${REQUEST_TIMEOUT_MS}ms", false)
            when (outcome) {
                is LoadOutcome.Loaded -> return Result.Filled(outcome.ad, index, id)
                is LoadOutcome.Failed -> {
                    lastError = "[$index] ${outcome.error}"
                    Logger.d("$label waterfall[$index] failed: ${outcome.error}")
                }
            }
        }
        return Result.Empty(lastError)
    }
}
