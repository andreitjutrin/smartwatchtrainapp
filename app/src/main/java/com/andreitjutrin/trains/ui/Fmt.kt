package com.andreitjutrin.trains.ui

import com.andreitjutrin.trains.data.Departure
import com.andreitjutrin.trains.data.LONDON
import com.andreitjutrin.trains.data.Status
import java.time.Instant
import java.time.format.DateTimeFormatter

/** Text shared by the tile and the app. */
object Fmt {
    private val HHMM = DateTimeFormatter.ofPattern("HH:mm")

    fun time(ms: Long): String = Instant.ofEpochMilli(ms).atZone(LONDON).format(HHMM)

    /** Departure time shown: expected when late with an estimate, otherwise scheduled. */
    fun dep(t: Departure): String = time(if (t.status == Status.LATE) t.effectiveDep else t.scheduledDep)

    fun stops(n: Int?): String? = when (n) {
        null -> null
        0 -> "direct"
        1 -> "1 stop"
        else -> "$n stops"
    }

    /** App card line 2, e.g. "P3 · On time · LNR · 6 stops". */
    fun details(t: Departure): String {
        val parts = mutableListOf<String>()
        if (t.status != Status.CANCELLED) parts += "P" + (t.platform ?: "–")
        parts += when (t.status) {
            Status.ON_TIME -> "On time"
            Status.LATE -> "${t.delayMin} min late (${time(t.scheduledDep)})"
            Status.LATE_NO_ESTIMATE -> "Delayed"
            Status.CANCELLED -> "Cancelled"
        }
        parts += t.operatorShort
        if (t.status != Status.CANCELLED) stops(t.stops)?.let { parts += it }
        return parts.joinToString(" · ")
    }
}
