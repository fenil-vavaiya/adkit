package com.roviora.adkit.rules

import com.roviora.adkit.config.CounterReset

/** Per-placement trigger counters with never / session / daily / after_show resets. */
internal class CounterStore(private val store: KeyValueStore) {

    fun incrementAndGet(placement: String, reset: CounterReset, session: Long, day: Int): Int = synchronized(this) {
        val next = current(placement, reset, session, day) + 1
        store.putLong(kCount(placement), next.toLong())
        store.putLong(kSession(placement), session)
        store.putLong(kDay(placement), day.toLong())
        next
    }

    /** Count as it stands now (after applying any due reset), without incrementing. */
    fun current(placement: String, reset: CounterReset, session: Long, day: Int): Int = synchronized(this) {
        val stale = when (reset) {
            CounterReset.SESSION -> store.getLong(kSession(placement)) != session
            CounterReset.DAILY -> store.getLong(kDay(placement)) != day.toLong()
            CounterReset.NEVER, CounterReset.AFTER_SHOW -> false
        }
        if (stale) 0 else store.getLong(kCount(placement)).toInt()
    }

    /** after_show: the count restarts at 0 and the placement remembers that an ad was shown. */
    fun resetAfterShow(placement: String) = synchronized(this) {
        store.putLong(kCount(placement), 0)
        store.putLong(kShown(placement), 1)
    }

    /** True once an after_show placement has shown an ad (start_after no longer applies). */
    fun hasShown(placement: String): Boolean = store.getLong(kShown(placement)) == 1L

    fun clearAll() = store.removeAll(PREFIX)

    private fun kCount(p: String) = "$PREFIX$p.n"
    private fun kSession(p: String) = "$PREFIX$p.s"
    private fun kDay(p: String) = "$PREFIX$p.d"
    private fun kShown(p: String) = "$PREFIX$p.shown"

    private companion object {
        const val PREFIX = "counter."
    }
}
