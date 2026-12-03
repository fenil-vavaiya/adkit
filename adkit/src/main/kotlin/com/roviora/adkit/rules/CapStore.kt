package com.roviora.adkit.rules

import com.roviora.adkit.AdFormat

/** Show history for cooldowns and per-session / per-day caps. */
internal class CapStore(private val store: KeyValueStore) {

    fun lastFullscreenShow(): Long = store.getLong(K_FS_LAST)
    fun lastFullscreenClose(): Long = store.getLong(K_FS_CLOSED)
    fun lastPlacementShow(placement: String): Long = store.getLong("$PREFIX.pl.$placement")
    fun lastAppOpenShow(): Long = store.getLong(K_AO_LAST)

    fun sessionShows(session: Long): Int = synchronized(this) {
        if (store.getLong(K_SESS_ID) == session) store.getLong(K_SESS_N).toInt() else 0
    }

    fun dayShows(day: Int): Int = synchronized(this) {
        if (store.getLong(K_DAY_ID) == day.toLong()) store.getLong(K_DAY_N).toInt() else 0
    }

    /**
     * Records a shown ad. [userChosen] rewarded ads neither count toward caps nor start the
     * global full-screen cooldown (CONFIG.md §3).
     */
    fun recordShow(placement: String, format: AdFormat, userChosen: Boolean, now: Long, session: Long, day: Int) = synchronized(this) {
        store.putLong("$PREFIX.pl.$placement", now)
        if (format == AdFormat.APP_OPEN) store.putLong(K_AO_LAST, now)
        if (userChosen) return@synchronized
        store.putLong(K_FS_LAST, now)
        store.putLong(K_SESS_N, sessionShows(session) + 1L)
        store.putLong(K_SESS_ID, session)
        store.putLong(K_DAY_N, dayShows(day) + 1L)
        store.putLong(K_DAY_ID, day.toLong())
    }

    fun recordFullscreenClosed(now: Long) = store.putLong(K_FS_CLOSED, now)

    fun clearAll() = store.removeAll("$PREFIX.")

    private companion object {
        const val PREFIX = "cap"
        const val K_FS_LAST = "$PREFIX.fs_last"
        const val K_FS_CLOSED = "$PREFIX.fs_closed"
        const val K_AO_LAST = "$PREFIX.ao_last"
        const val K_SESS_ID = "$PREFIX.sess_id"
        const val K_SESS_N = "$PREFIX.sess_n"
        const val K_DAY_ID = "$PREFIX.day_id"
        const val K_DAY_N = "$PREFIX.day_n"
    }
}
