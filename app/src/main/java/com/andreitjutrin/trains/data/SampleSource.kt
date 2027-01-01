package com.andreitjutrin.trains.data

import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZonedDateTime

/**
 * Made-up but realistic MK ⇄ Euston trains, used until the API key arrives. Same rules as the live board:
 * the query's offset/window and the 9-row cap. It includes a delayed train, a cancelled train, one late
 * without an estimate and one very late train, so every row style can be checked on the watch.
 */
class SampleSource(private val clock: () -> Long = System::currentTimeMillis) : DepartureSource {
    override val isSample = true

    /** Minute past the hour, operator, stops, journey minutes. */
    private data class Slot(val minute: Int, val operator: String, val stops: Int, val journey: Int)

    private val toLondon = listOf(
        Slot(2, "London Northwestern Railway", 3, 46),
        Slot(13, "Avanti West Coast", 0, 34),
        Slot(20, "London Northwestern Railway", 9, 62),
        Slot(29, "Avanti West Coast", 1, 39),
        Slot(43, "Avanti West Coast", 0, 33),
        Slot(50, "London Northwestern Railway", 9, 61),
    )
    private val toMk = listOf(
        Slot(7, "Avanti West Coast", 0, 33),
        Slot(14, "London Northwestern Railway", 3, 45),
        Slot(24, "London Northwestern Railway", 9, 61),
        Slot(37, "Avanti West Coast", 1, 38),
        Slot(46, "London Northwestern Railway", 3, 44),
        Slot(54, "London Northwestern Railway", 9, 62),
    )

    private fun slots(d: Direction) = if (d == Direction.TO_LONDON) toLondon else toMk

    override suspend fun board(q: BoardQuery): List<Departure> {
        delay(400L + (q.offset % 7) * 60L) // feel like a network call
        return trains(q)
    }

    fun trains(q: BoardQuery): List<Departure> {
        val now = Instant.ofEpochMilli(clock()).atZone(LONDON)
        val from = now.plusMinutes(q.offset.toLong())
        val to = from.plusMinutes(q.window.toLong())
        val slots = slots(q.direction)

        val out = mutableListOf<Departure>()
        // A very late train: due 38 minutes ago, leaving in 5 (+43). Only in the first window, like a live board.
        if (q.offset == 0) {
            val sched = now.minusMinutes(38).withSecond(0).withNano(0)
            out += make(q.direction, sched, slots[1], Kind.VERY_LATE, now)
        }
        var hour = from.withMinute(0).withSecond(0).withNano(0)
        while (!hour.isAfter(to)) {
            for (slot in slots) {
                val t = hour.withMinute(slot.minute)
                val overnight = t.hour == 0 && t.minute > 30 || t.hour in 1..4 // no trains 00:31-04:59
                if (!t.isBefore(from) && t.isBefore(to) && !overnight) out += make(q.direction, t, slot, kindFor(t), now)
            }
            hour = hour.plusHours(1)
        }
        return out.sortedBy { it.scheduledDep }.take(q.rows)
    }

    private enum class Kind { NORMAL, LATE, CANCELLED, NO_ESTIMATE, VERY_LATE }

    /** Stable per train, so the tile and the app agree. */
    private fun kindFor(t: ZonedDateTime): Kind = when (Math.floorMod(t.toEpochSecond() / 60, 11L).toInt()) {
        3 -> Kind.LATE
        6 -> Kind.CANCELLED
        9 -> Kind.NO_ESTIMATE
        else -> Kind.NORMAL
    }

    private fun make(d: Direction, sched: ZonedDateTime, slot: Slot, kind: Kind, now: ZonedDateTime): Departure {
        val schedMs = sched.toInstant().toEpochMilli()
        val arrMs = sched.plusMinutes(slot.journey.toLong()).toInstant().toEpochMilli()
        val lateMin = when (kind) { Kind.LATE -> 7; Kind.VERY_LATE -> 43; else -> 0 }
        val platformKnown = d == Direction.TO_LONDON || sched.isBefore(now.plusMinutes(15))
        val platform = when {
            kind == Kind.CANCELLED -> null
            !platformKnown -> null
            d == Direction.TO_LONDON -> if (slot.operator.startsWith("Avanti")) "4" else "3"
            else -> listOf("8", "11", "13", "15", "9", "16")[slots(d).indexOf(slot)]
        }
        return Departure(
            id = "sample-${d.name}-${sched.toEpochSecond() / 60}",
            scheduledDep = schedMs,
            expectedDep = when (kind) {
                Kind.CANCELLED, Kind.NO_ESTIMATE -> null
                else -> schedMs + lateMin * 60_000L
            },
            status = when (kind) {
                Kind.LATE, Kind.VERY_LATE -> Status.LATE
                Kind.CANCELLED -> Status.CANCELLED
                Kind.NO_ESTIMATE -> Status.LATE_NO_ESTIMATE
                Kind.NORMAL -> Status.ON_TIME
            },
            platform = platform,
            operator = slot.operator,
            scheduledArr = arrMs,
            expectedArr = if (kind == Kind.NO_ESTIMATE || kind == Kind.CANCELLED) null else arrMs + lateMin * 60_000L,
            stops = slot.stops,
        )
    }
}
