package com.roviora.adkit.util

import java.util.Calendar
import java.util.TimeZone

/** Time source for the rules engine. Wall-clock millis; local days come from [timeZone]. */
internal interface Clock {
    fun now(): Long
    val timeZone: TimeZone get() = TimeZone.getDefault()
}

internal object SystemClock : Clock {
    override fun now(): Long = System.currentTimeMillis()
}

/** A clock the Simulator moves by hand. Thread-safe. */
internal class FakeClock(start: Long = System.currentTimeMillis()) : Clock {
    @Volatile
    private var current: Long = start

    override fun now(): Long = current

    fun advanceBy(millis: Long) {
        synchronized(this) { current += millis.coerceAtLeast(0) }
    }

    /** Jumps to 09:00 local time on the next calendar day. */
    fun nextDay() {
        synchronized(this) {
            val cal = Calendar.getInstance(timeZone).apply {
                timeInMillis = current
                add(Calendar.DAY_OF_YEAR, 1)
                set(Calendar.HOUR_OF_DAY, 9)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            current = cal.timeInMillis
        }
    }
}

/** A local-calendar day number (yyyy * 1000 + day-of-year) — changes at local midnight. */
internal fun Clock.dayKey(at: Long = now()): Int {
    val cal = Calendar.getInstance(timeZone).apply { timeInMillis = at }
    return cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
}
