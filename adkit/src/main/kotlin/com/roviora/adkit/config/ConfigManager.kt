package com.roviora.adkit.config

import android.content.Context
import com.roviora.adkit.ConfigSource
import com.roviora.adkit.util.Logger
import com.roviora.adkit.util.guard
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Everything the harness needs to explain the current config. */
internal data class ResolvedConfig(
    val config: AdKitConfig,
    val json: JSONObject,
    val sources: Map<String, ConfigSource>,
    val firebaseAvailable: Boolean,
    val lastFetchMillis: Long,
    val lastFetchStatus: String,
    val lastError: String?,
    val localOverride: String?,
)

/**
 * Owns the config layers: library → app defaults → remote (fresh, else last good) → local override.
 * All parsing happens on [Dispatchers.Default]; disk on [Dispatchers.IO].
 */
internal class ConfigManager(
    private val context: Context,
    private val defaultsRes: Int,
    remoteKey: String,
    minFetchIntervalSec: Long,
    private val scope: CoroutineScope,
    private val onConfigError: (String) -> Unit,
    private val onApplied: (ConfigSource) -> Unit,
) {
    private val store = LastGoodStore(context)
    private val remote = RemoteConfigSource(context, remoteKey, minFetchIntervalSec)
    private val mutex = Mutex()

    private val libraryLayer: JSONObject = AdKitConfig.LIBRARY_DEFAULTS.toJson()
    private var appLayer = JSONObject()
    private var remoteLayer: JSONObject? = null
    private var remoteFresh = false
    private var overrideLayer: JSONObject? = null
    private var overrideRaw: String? = null
    private var lastFetchStatus = "not fetched"
    private var lastError: String? = null

    private val _state = MutableStateFlow(
        ResolvedConfig(AdKitConfig.LIBRARY_DEFAULTS, libraryLayer, emptyMap(), false, 0, lastFetchStatus, null, null)
    )
    val state: StateFlow<ResolvedConfig> = _state
    val current: AdKitConfig get() = _state.value.config

    private val localReady = CompletableDeferred<Unit>()
    private val firstFetch = CompletableDeferred<Unit>()

    /** Loads local layers, then fetches remote in the background. Returns immediately. */
    fun start() {
        scope.launch(Dispatchers.Default) {
            guard("config local load") { loadLocalLayers() }
            localReady.complete(Unit)
            guard("config remote fetch") { fetchRemote(FIRST_FETCH_TIMEOUT_MS) }
            firstFetch.complete(Unit)
            remote.listen { value -> scope.launch(Dispatchers.Default) { applyRemote(value, "real-time update") } }
        }
    }

    /** Waits until local layers are applied and the first fetch finished, at most [timeoutMs]. */
    suspend fun awaitReady(timeoutMs: Long): Boolean = withTimeoutOrNull(timeoutMs) {
        localReady.await()
        firstFetch.await()
        true
    } ?: false

    suspend fun awaitLocal() = localReady.await()

    fun forceFetch() {
        scope.launch(Dispatchers.Default) { guard("force fetch") { fetchRemote(FORCE_FETCH_TIMEOUT_MS) } }
    }

    /** Applies a pasted override. Unparseable → rejected, previous config stays. */
    suspend fun setOverride(raw: String): ParsedLayer = withContext(Dispatchers.Default) {
        val parsed = ConfigParser.parse(raw)
        mutex.withLock {
            if (parsed.json == null) {
                val reason = "local override rejected: ${parsed.errors.joinToString()}"
                lastError = reason
                Logger.w(reason)
                publish()
            } else {
                overrideLayer = parsed.json
                overrideRaw = raw
                lastError = if (parsed.errors.isEmpty()) null else "local override values dropped: ${parsed.errors.joinToString("; ")}"
                withContext(Dispatchers.IO) { store.localOverride = raw }
                publish()
            }
        }
        if (parsed.json != null) onApplied(ConfigSource.LOCAL_OVERRIDE)
        parsed
    }

    suspend fun clearOverride() = withContext(Dispatchers.Default) {
        mutex.withLock {
            overrideLayer = null
            overrideRaw = null
            withContext(Dispatchers.IO) { store.localOverride = null }
            publish()
        }
    }

    private suspend fun loadLocalLayers() {
        val rawDefaults = withContext(Dispatchers.IO) {
            if (defaultsRes == 0) null
            else guard("read defaultsJson") {
                context.resources.openRawResource(defaultsRes).bufferedReader().use { it.readText() }
            }
        }
        val (lastGood, override) = withContext(Dispatchers.IO) { store.lastGoodRemote to store.localOverride }
        mutex.withLock {
            val app = ConfigParser.parse(rawDefaults)
            if (app.errors.isNotEmpty()) Logger.e("App defaults have problems: ${app.errors.joinToString("; ")}")
            appLayer = app.json ?: JSONObject()
            lastGood?.let { ConfigParser.parse(it).json }?.let { remoteLayer = it; remoteFresh = false }
            override?.let { raw -> ConfigParser.parse(raw).json?.let { overrideLayer = it; overrideRaw = raw } }
            publish()
        }
        onApplied(if (remoteLayer != null) ConfigSource.REMOTE_CACHED else ConfigSource.APP_DEFAULT)
    }

    private suspend fun fetchRemote(timeoutMs: Long) {
        if (!remote.isAvailable) {
            mutex.withLock { lastFetchStatus = "Firebase not initialised: using app defaults + last good"; publish() }
            Logger.i(lastFetchStatus)
            return
        }
        val fetch = remote.fetch(timeoutMs)
        mutex.withLock { lastFetchStatus = fetch.status }
        if (fetch.ok) {
            withContext(Dispatchers.IO) { store.lastFetchMillis = System.currentTimeMillis() }
            applyRemote(fetch.value, "fetch")
        } else {
            Logger.w("Remote Config fetch: ${fetch.status}")
            mutex.withLock { publish() }
        }
    }

    private suspend fun applyRemote(raw: String?, origin: String) {
        val parsed = if (raw == null) null else ConfigParser.parse(raw)
        var error: String? = null
        mutex.withLock {
            when {
                raw == null -> {
                    // Parameter not set remotely: fall back to app defaults.
                    remoteLayer = null
                    withContext(Dispatchers.IO) { store.lastGoodRemote = null }
                }
                parsed?.json == null -> {
                    error = "remote config rejected ($origin): ${parsed?.errors?.joinToString()}"
                    lastError = error // keep last good
                }
                else -> {
                    remoteLayer = parsed.json
                    remoteFresh = true
                    if (parsed.errors.isNotEmpty()) error = "remote values dropped ($origin): ${parsed.errors.joinToString("; ")}"
                    lastError = error
                    withContext(Dispatchers.IO) { store.lastGoodRemote = parsed.json.toString() }
                }
            }
            publish()
        }
        error?.let { Logger.w(it); onConfigError(it) }
        if (raw != null && parsed?.json != null) onApplied(ConfigSource.REMOTE)
    }

    /** Re-resolves and publishes. Caller holds [mutex]. */
    private suspend fun publish() {
        val layers = buildList {
            add(ConfigMerger.Layer(ConfigSource.LIBRARY_DEFAULT, libraryLayer))
            add(ConfigMerger.Layer(ConfigSource.APP_DEFAULT, appLayer))
            remoteLayer?.let { add(ConfigMerger.Layer(if (remoteFresh) ConfigSource.REMOTE else ConfigSource.REMOTE_CACHED, it)) }
            overrideLayer?.let { add(ConfigMerger.Layer(ConfigSource.LOCAL_OVERRIDE, it)) }
        }
        val merged = ConfigMerger.merge(layers)
        val config = AdKitConfig.fromJson(merged.merged)
        val fetchMs = withContext(Dispatchers.IO) { store.lastFetchMillis }
        _state.value = ResolvedConfig(
            config = config,
            json = config.toJson(),
            sources = merged.sources,
            firebaseAvailable = remote.isAvailable,
            lastFetchMillis = fetchMs,
            lastFetchStatus = lastFetchStatus,
            lastError = lastError,
            localOverride = overrideRaw,
        )
    }

    private companion object {
        const val FIRST_FETCH_TIMEOUT_MS = 10_000L
        const val FORCE_FETCH_TIMEOUT_MS = 15_000L
    }
}
