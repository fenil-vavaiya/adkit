package com.roviora.adkit.ui

import android.app.Activity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import com.roviora.adkit.R
import com.roviora.adkit.util.guard
import com.roviora.adkit.util.isUsable
import java.lang.ref.WeakReference

/**
 * "Loading ad…" scrim laid over the Activity's decor view while AdKit waits for (or briefly
 * before) a full-screen ad. It blocks touches. Held weakly; always removed before the ad shows.
 */
internal class LoadingOverlay {
    private var current: WeakReference<View>? = null

    fun show(activity: Activity) {
        guard("show loading overlay") {
            hide()
            if (!activity.isUsable()) return@guard
            val root = activity.window?.decorView as? ViewGroup ?: return@guard
            val view = LayoutInflater.from(activity).inflate(R.layout.adkit_loading_overlay, root, false)
            root.addView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            current = WeakReference(view)
        }
    }

    fun hide() {
        guard("hide loading overlay") {
            current?.get()?.let { v -> (v.parent as? ViewGroup)?.removeView(v) }
            current = null
        }
    }
}
