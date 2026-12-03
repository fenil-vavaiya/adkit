package com.roviora.adkit.config

import android.content.Context
import com.google.android.gms.tasks.Task
import com.google.firebase.FirebaseApp
import com.google.firebase.remoteconfig.ConfigUpdate
import com.google.firebase.remoteconfig.ConfigUpdateListener
import com.google.firebase.remoteconfig.ConfigUpdateListenerRegistration
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.google.firebase.remoteconfig.FirebaseRemoteConfigException
import com.google.firebase.remoteconfig.FirebaseRemoteConfigSettings
import com.roviora.adkit.util.Logger
import com.roviora.adkit.util.guard
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Result of one fetch. [value] is null when the parameter has no remote value (not set in the console). */
internal data class RemoteFetch(val ok: Boolean, val status: String, val value: String?)

/**
 * Firebase Remote Config, optional at runtime: every call is a no-op when the host has no
 * initialised FirebaseApp (no google-services.json) or Firebase classes are missing.
 */
internal class RemoteConfigSource(
    private val context: Context,
    private val key: String,
    private val minFetchIntervalSec: Long,
) {
    private var registration: ConfigUpdateListenerRegistration? = null

    val isAvailable: Boolean by lazy {
        try {
            FirebaseApp.getApps(context).isNotEmpty()
        } catch (t: Throwable) {
            Logger.w("Firebase not available: ${t.javaClass.simpleName}")
            false
        }
    }

    private val remoteConfig: FirebaseRemoteConfig? by lazy {
        if (!isAvailable) return@lazy null
        guard("Remote Config setup") {
            FirebaseRemoteConfig.getInstance().also {
                it.setConfigSettingsAsync(
                    FirebaseRemoteConfigSettings.Builder().setMinimumFetchIntervalInSeconds(minFetchIntervalSec).build()
                )
            }
        }
    }

    /** fetchAndActivate, waiting at most [timeoutMs]. Never throws. */
    suspend fun fetch(timeoutMs: Long): RemoteFetch {
        val rc = remoteConfig ?: return RemoteFetch(false, "firebase unavailable", null)
        val result = withTimeoutOrNull(timeoutMs) {
            try {
                rc.fetchAndActivate().awaitOrNull()
                RemoteFetch(true, "ok", currentValue())
            } catch (t: Throwable) {
                RemoteFetch(false, "failed: ${t.message ?: t.javaClass.simpleName}", null)
            }
        }
        return result ?: RemoteFetch(false, "timeout after ${timeoutMs}ms (fetch continues in background)", null)
    }

    /** The activated remote value, or null when the parameter has no remote value. */
    fun currentValue(): String? = remoteConfig?.let { rc ->
        guard("Remote Config read") {
            val v = rc.getValue(key)
            if (v.source == FirebaseRemoteConfig.VALUE_SOURCE_REMOTE) v.asString() else null
        }
    }

    /** Real-time updates: [onValue] gets the newly activated value whenever [key] changes. */
    fun listen(onValue: (String?) -> Unit) {
        val rc = remoteConfig ?: return
        if (registration != null) return
        registration = guard("Remote Config real-time listener") {
            rc.addOnConfigUpdateListener(object : ConfigUpdateListener {
                override fun onUpdate(configUpdate: ConfigUpdate) {
                    if (key !in configUpdate.updatedKeys) return
                    rc.activate().addOnCompleteListener { guard("real-time apply") { onValue(currentValue()) } }
                }

                override fun onError(error: FirebaseRemoteConfigException) {
                    Logger.w("Remote Config real-time error: ${error.code}", error)
                }
            })
        }
    }
}

/** Awaits a Play Services Task without the kotlinx-coroutines-play-services dependency. */
internal suspend fun <T> Task<T>.awaitOrNull(): T? = suspendCancellableCoroutine { cont ->
    addOnCompleteListener { task ->
        if (!cont.isActive) return@addOnCompleteListener
        if (task.isSuccessful) cont.resume(task.result)
        else cont.resumeWith(Result.failure(task.exception ?: IllegalStateException("task failed")))
    }
}
