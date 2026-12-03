package com.roviora.adkit

/**
 * Positions for native ads inside a RecyclerView list: one ad after every N content items, where
 * N = the placement's `extras.every_n_items` (or [defaultEveryN]). When ads can't show (off,
 * premium, disabled) the list has no ad rows at all.
 *
 * ```kotlin
 * val ads = AdKitNativeList("list_native")
 * override fun getItemCount() = ads.totalCount(items.size)
 * override fun getItemViewType(pos: Int) = if (ads.isAdPosition(pos)) AD else ITEM
 * // ITEM rows: items[ads.contentPosition(pos)]
 * // AD rows:   ads.bind(holder.container, viewLifecycleOwner)
 * ```
 * Call `notifyDataSetChanged()` when [AdKit.events] reports a premium/config change if the count
 * must update. Snapshot [everyN] / [enabled] per data change for stable positions.
 */
public class AdKitNativeList(
    public val placement: String,
    private val defaultEveryN: Int = 8,
) {
    /** Content items between two ads (≥ 1). */
    public val everyN: Int get() = AdKit.placementExtra(placement, EXTRA_EVERY_N, defaultEveryN).coerceAtLeast(1)

    /** Whether ad rows are inserted at all right now. */
    public val enabled: Boolean get() = AdKit.isInlineEnabled(placement)

    public fun adCount(contentCount: Int): Int = if (enabled && contentCount > 0) contentCount / everyN else 0

    public fun totalCount(contentCount: Int): Int = contentCount + adCount(contentCount)

    /** True when [position] (adapter position) is an ad row: after every [everyN] content rows. */
    public fun isAdPosition(position: Int): Boolean = enabled && (position + 1) % (everyN + 1) == 0

    /** The content index shown at adapter [position] (must not be an ad position). */
    public fun contentPosition(position: Int): Int = if (enabled) position - (position + 1) / (everyN + 1) else position

    /** Binds a native ad into an ad row's container (re-binding a recycled row keeps its ad). */
    public fun bind(
        container: android.view.ViewGroup,
        lifecycleOwner: androidx.lifecycle.LifecycleOwner,
        template: NativeTemplate = NativeTemplate.SMALL,
        @androidx.annotation.LayoutRes customLayout: Int = 0,
    ) {
        AdKit.bindNative(container, lifecycleOwner, placement, template, customLayout)
    }

    public companion object {
        public const val EXTRA_EVERY_N: String = "every_n_items"
    }
}
