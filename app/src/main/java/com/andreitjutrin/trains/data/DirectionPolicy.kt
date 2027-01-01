package com.andreitjutrin.trains.data

import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * Before 12:00 → MK to Euston, from 12:00 → Euston to MK. A swap overrides that until the next switch
 * (12:00 or midnight), then it goes back to automatic.
 */
object DirectionPolicy {
    val SWITCH: LocalTime = LocalTime.NOON

    data class Override(val direction: Direction, val untilMs: Long)

    fun automatic(now: ZonedDateTime): Direction =
        if (now.toLocalTime().isBefore(SWITCH)) Direction.TO_LONDON else Direction.TO_MK

    fun current(now: ZonedDateTime, override: Override?): Direction =
        if (override != null && now.toInstant().toEpochMilli() < override.untilMs) override.direction
        else automatic(now)

    /** The override to store after a swap, or null when swapping lands back on the automatic direction. */
    fun swap(now: ZonedDateTime, override: Override?): Override? {
        val target = current(now, override).opposite
        return if (target == automatic(now)) null else Override(target, nextSwitch(now))
    }

    fun nextSwitch(now: ZonedDateTime): Long {
        val noon = now.toLocalDate().atTime(SWITCH).atZone(now.zone)
        val next = if (now.isBefore(noon)) noon else now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
        return next.toInstant().toEpochMilli()
    }
}
