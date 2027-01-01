package com.andreitjutrin.trains.data

import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZonedDateTime

/**
 * Parses a National Rail Live Departure Board `GetDepBoardWithDetails` JSON response.
 *
 * Field names follow the documented LDBWS objects (trainServices, std, etd, platform, operator, isCancelled,
 * serviceID, subsequentCallingPoints[].callingPoint[] with crs, st, et, at). Lookups ignore case so small
 * naming differences in the Rail Data Marketplace JSON don't break it. To verify against a real response once
 * we have the API key.
 */
object LdbParser {

    fun parse(json: String, direction: Direction, fallbackNow: ZonedDateTime): List<Departure> {
        val root = JSONObject(json)
        val ref = root.str("generatedAt")?.let { parseInstant(it) } ?: fallbackNow
        val services = root.arr("trainServices") ?: return emptyList()
        return (0 until services.length()).mapNotNull { i ->
            services.optJSONObject(i)?.let { parseService(it, direction, ref) }
        }
    }

    private fun parseService(s: JSONObject, direction: Direction, ref: ZonedDateTime): Departure? {
        val std = s.str("std")?.let { parseTime(it) } ?: return null
        val scheduledDep = resolve(std, ref)
        val etd = s.str("etd")?.trim().orEmpty()
        val cancelled = s.bool("isCancelled") || etd.equals("Cancelled", ignoreCase = true)

        var status: Status
        var expectedDep: Long?
        when {
            cancelled -> { status = Status.CANCELLED; expectedDep = null }
            etd.equals("Delayed", ignoreCase = true) -> { status = Status.LATE_NO_ESTIMATE; expectedDep = null }
            parseTime(etd) != null -> {
                expectedDep = resolveNear(parseTime(etd)!!, scheduledDep)
                status = if (expectedDep > scheduledDep + 30_000) Status.LATE else Status.ON_TIME
            }
            // "On time", "No report", empty: treat as on time.
            else -> { status = Status.ON_TIME; expectedDep = scheduledDep }
        }

        // Destination: the first calling-point list that contains the destination station.
        var stops: Int? = null
        var scheduledArr: Long? = null
        var expectedArr: Long? = null
        val lists = s.arr("subsequentCallingPoints")
        if (lists != null) {
            for (i in 0 until lists.length()) {
                val points = lists.optJSONObject(i)?.arr("callingPoint") ?: continue
                val idx = (0 until points.length()).firstOrNull {
                    points.optJSONObject(it)?.str("crs").equals(direction.to.crs, ignoreCase = true)
                } ?: continue
                stops = idx
                val dest = points.getJSONObject(idx)
                val st = dest.str("st")?.let { parseTime(it) }
                if (st != null) {
                    scheduledArr = resolveNear(st, scheduledDep, afterOnly = true)
                    val live = dest.str("at") ?: dest.str("et")
                    expectedArr = when {
                        live == null -> null
                        live.equals("On time", ignoreCase = true) -> scheduledArr
                        parseTime(live) != null -> resolveNear(parseTime(live)!!, scheduledArr, afterOnly = false)
                        else -> null // "Delayed", "Cancelled", "No report"
                    }
                }
                break
            }
        }

        return Departure(
            id = s.str("serviceID") ?: "${s.str("std")}-${s.str("operatorCode")}",
            scheduledDep = scheduledDep,
            expectedDep = expectedDep,
            status = status,
            platform = s.str("platform")?.takeIf { it.isNotBlank() },
            operator = s.str("operator") ?: "",
            scheduledArr = scheduledArr,
            expectedArr = expectedArr,
            stops = stops,
        )
    }

    // ---- time helpers -------------------------------------------------------------------------------------

    fun parseTime(s: String): LocalTime? =
        Regex("""^(\d{1,2}):(\d{2})$""").matchEntire(s.trim())?.let {
            val h = it.groupValues[1].toInt(); val m = it.groupValues[2].toInt()
            if (h in 0..23 && m in 0..59) LocalTime.of(h, m) else null
        }

    private fun parseInstant(s: String): ZonedDateTime? =
        runCatching { OffsetDateTime.parse(s).atZoneSameInstant(LONDON) }.getOrNull()

    /** Puts a board time on the day nearest to [ref] (handles boards that cross midnight). */
    fun resolve(t: LocalTime, ref: ZonedDateTime): Long {
        var c = ref.with(t).withSecond(0).withNano(0)
        val diff = Duration.between(ref, c)
        if (diff > Duration.ofHours(12)) c = c.minusDays(1)
        if (diff < Duration.ofHours(-12)) c = c.plusDays(1)
        return c.toInstant().toEpochMilli()
    }

    /**
     * Puts [t] on the day nearest to [anchorMs]. With [afterOnly], the result is never before the anchor
     * (an arrival is always after the departure, so 23:50 → 00:25 is the next day).
     */
    fun resolveNear(t: LocalTime, anchorMs: Long, afterOnly: Boolean = false): Long {
        val anchor = java.time.Instant.ofEpochMilli(anchorMs).atZone(LONDON)
        var c = anchor.with(t).withSecond(0).withNano(0)
        if (afterOnly) {
            if (c.isBefore(anchor)) c = c.plusDays(1)
        } else {
            val diff = Duration.between(anchor, c)
            if (diff > Duration.ofHours(12)) c = c.minusDays(1)
            if (diff < Duration.ofHours(-12)) c = c.plusDays(1)
        }
        return c.toInstant().toEpochMilli()
    }

    // ---- case-insensitive JSON access ---------------------------------------------------------------------

    private fun JSONObject.key(name: String): String? =
        if (has(name)) name else keys().asSequence().firstOrNull { it.equals(name, ignoreCase = true) }

    private fun JSONObject.str(name: String): String? =
        key(name)?.let { if (isNull(it)) null else opt(it)?.toString() }

    private fun JSONObject.bool(name: String): Boolean =
        key(name)?.let { optBoolean(it, false) || optString(it).equals("true", ignoreCase = true) } ?: false

    /** An array, or a single object wrapped as an array (some JSON converters collapse one-item lists). */
    private fun JSONObject.arr(name: String): JSONArray? {
        val k = key(name) ?: return null
        return when (val v = opt(k)) {
            is JSONArray -> v
            is JSONObject -> JSONArray().put(v)
            else -> null
        }
    }
}
