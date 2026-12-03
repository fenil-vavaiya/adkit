package com.roviora.adkit.util

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import java.lang.ref.WeakReference

internal val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

internal val isMainThread: Boolean get() = Looper.myLooper() == Looper.getMainLooper()

internal fun runOnMain(block: () -> Unit) {
    if (isMainThread) block() else mainHandler.post(block)
}

/** True when an ad (or a consent form) may be shown on this Activity right now. */
internal fun Activity.isUsable(): Boolean =
    !isFinishing && !isDestroyed

internal fun Activity.isResumedAndUsable(): Boolean {
    if (!isUsable()) return false
    val owner = this as? LifecycleOwner ?: return true // plain Activity: best effort
    return owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
}

/** Calls [onDestroy] once when [owner] is destroyed (immediately if it already is). */
internal fun onDestroyed(owner: LifecycleOwner, onDestroy: () -> Unit) {
    runOnMain {
        val lifecycle = owner.lifecycle
        if (lifecycle.currentState == Lifecycle.State.DESTROYED) {
            onDestroy()
            return@runOnMain
        }
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                owner.lifecycle.removeObserver(this)
                onDestroy()
            }
        })
    }
}

/** Tracks the current resumed Activity weakly, never holding one past its lifetime. */
internal class ActivityTracker : Application.ActivityLifecycleCallbacks {
    private var resumed: WeakReference<Activity>? = null
    private val firstResumeListeners = mutableListOf<(Activity) -> Unit>()

    /** Called on every Activity resume (main thread). */
    var onResumed: ((Activity) -> Unit)? = null

    val currentResumed: Activity? get() = resumed?.get()?.takeIf { it.isUsable() }

    /** Runs [block] with the first Activity that resumes (now, if one already is). Main thread. */
    fun onFirstResumed(block: (Activity) -> Unit) {
        val now = currentResumed
        if (now != null) block(now) else firstResumeListeners += block
    }

    override fun onActivityResumed(activity: Activity) {
        resumed = WeakReference(activity)
        if (firstResumeListeners.isNotEmpty()) {
            val pending = firstResumeListeners.toList()
            firstResumeListeners.clear()
            pending.forEach { guard("first-resume listener") { it(activity) } }
        }
        // onActivityResumed runs before the Activity's Lifecycle reaches RESUMED: hand over after
        // this resume completes, so "is the Activity resumed?" checks see the truth.
        val ref = WeakReference(activity)
        mainHandler.post {
            val a = ref.get() ?: return@post
            if (resumed?.get() === a) onResumed?.let { guard("resume listener") { it(a) } }
        }
    }

    override fun onActivityPaused(activity: Activity) {
        if (resumed?.get() === activity) resumed = null
    }

    override fun onActivityDestroyed(activity: Activity) {
        if (resumed?.get() === activity) resumed = null
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
}
