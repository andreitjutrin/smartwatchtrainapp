package com.andreitjutrin.trains.data

import java.time.ZoneId

val LONDON: ZoneId = ZoneId.of("Europe/London")

enum class Station(val crs: String, val short: String) {
    MKC("MKC", "MK"),
    EUS("EUS", "EUSTON"),
}

enum class Direction(val from: Station, val to: Station) {
    TO_LONDON(Station.MKC, Station.EUS),
    TO_MK(Station.EUS, Station.MKC);

    val opposite: Direction get() = if (this == TO_LONDON) TO_MK else TO_LONDON

    /** Header text, e.g. "MK → EUSTON". */
    val title: String get() = "${from.short} → ${to.short}"
}

enum class Status { ON_TIME, LATE, LATE_NO_ESTIMATE, CANCELLED }

/**
 * One train. Times are epoch milliseconds, already resolved to the right day.
 * [expectedDep] is null when the train is cancelled or late without an estimate.
 * [expectedArr] is null when there is no live arrival estimate.
 */
data class Departure(
    val id: String,
    val scheduledDep: Long,
    val expectedDep: Long?,
    val status: Status,
    val platform: String?,
    val operator: String,
    val scheduledArr: Long?,
    val expectedArr: Long?,
    val stops: Int?,
) {
    /** When the train will actually leave: expected if known, otherwise scheduled. Used for sorting and dropping. */
    val effectiveDep: Long get() = expectedDep ?: scheduledDep

    /** Minutes late, only for [Status.LATE]. */
    val delayMin: Int? get() =
        if (status == Status.LATE && expectedDep != null) ((expectedDep - scheduledDep) / 60_000).toInt() else null

    /** Arrival shown to the user: live estimate if there is one, otherwise scheduled. */
    val shownArr: Long? get() = if (status == Status.LATE_NO_ESTIMATE) scheduledArr else expectedArr ?: scheduledArr

    /**
     * Journey time in minutes. Live times where available; scheduled times for a late train without an estimate;
     * null for a cancelled train or when the destination time is unknown.
     */
    val durationMin: Int? get() = when (status) {
        Status.CANCELLED -> null
        Status.LATE_NO_ESTIMATE -> scheduledArr?.let { ((it - scheduledDep) / 60_000).toInt() }
        else -> shownArr?.let { ((it - effectiveDep) / 60_000).toInt() }
    }

    /**
     * When the row should disappear, by the watch clock: 30 s after the expected departure. A cancelled train goes
     * at its scheduled time. A train that's late with no estimate hasn't left at its scheduled time, so it stays
     * for up to 30 minutes after it (the next fetch updates it).
     */
    val leavesAt: Long get() = when (status) {
        Status.LATE_NO_ESTIMATE -> scheduledDep + 30 * 60_000L
        else -> effectiveDep + 30_000L
    }

    fun hasLeft(nowMs: Long): Boolean = nowMs >= leavesAt

    /** Short operator name for the app cards. */
    val operatorShort: String get() = when {
        operator.contains("Avanti", ignoreCase = true) -> "Avanti"
        operator.contains("Northwestern", ignoreCase = true) || operator.contains("London Midland", true) -> "LNR"
        operator.contains("Caledonian", ignoreCase = true) -> "Caledonian Sleeper"
        else -> operator
    }
}

enum class ErrorKind { OFFLINE, KEY, UNAVAILABLE }

/** What the tile and the app draw. */
data class Board(
    val direction: Direction,
    val trains: List<Departure>,
    /** When [trains] were fetched (epoch ms), or null if we never had any. */
    val fetchedAt: Long?,
    /** Set when the last attempt failed; [trains] are then the cached list (may be empty). */
    val error: ErrorKind? = null,
    val sample: Boolean = false,
)
