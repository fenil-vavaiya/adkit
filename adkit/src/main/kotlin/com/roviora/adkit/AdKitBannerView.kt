package com.roviora.adkit

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout
import androidx.lifecycle.findViewTreeLifecycleOwner

/**
 * A banner slot for XML layouts:
 * ```xml
 * <com.roviora.adkit.AdKitBannerView
 *     android:layout_width="match_parent"
 *     android:layout_height="wrap_content"
 *     app:adkit_placement="home_banner" />
 * ```
 * Binds itself when attached, to the nearest view-tree LifecycleOwner (Activity or Fragment
 * view). Collapses (GONE) whenever no banner can show.
 */
public class AdKitBannerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    /** The banner placement name. Setting it while attached re-binds. */
    public var placement: String? = null
        set(value) {
            field = value
            if (isAttachedToWindow) bind()
        }

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.adkit_BannerView, defStyleAttr, 0)
        try {
            placement = a.getString(R.styleable.adkit_BannerView_adkit_placement)
        } finally {
            a.recycle()
        }
        if (isInEditMode) minimumHeight = (50 * resources.displayMetrics.density).toInt()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bind()
    }

    private fun bind() {
        if (isInEditMode) return
        val p = placement ?: return
        val owner = findViewTreeLifecycleOwner() ?: return
        AdKit.bindBanner(this, owner, p)
    }
}
