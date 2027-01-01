package com.andreitjutrin.trains.data

import com.andreitjutrin.trains.ui.Fmt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZonedDateTime

class LogicTest {

    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int): ZonedDateTime =
        LocalDateTime.of(y, mo, d, h, mi).atZone(LONDON)

    private fun board(): List<Departure> {
        val json = javaClass.classLoader!!.getResource("board_mkc_eus.json")!!.readText()
        return LdbParser.parse(json, Direction.TO_LONDON, at(2027, 1, 4, 7, 26))
    }

    // ---- parsing and row rules ------------------------------------------------------------------------------

    @Test fun parsesAllServices() {
        assertEquals(listOf("verylate1", "ontime1", "stopping1", "late1", "cancelled1", "noestimate1"), board().map { it.id })
    }

    @Test fun onTimeDirectTrain() {
        val t = board().first { it.id == "ontime1" }
        assertEquals(Status.ON_TIME, t.status)
        assertEquals("07:32", Fmt.dep(t))
        assertEquals(33, t.durationMin)
        assertEquals(0, t.stops)
        assertEquals("P4 · On time · Avanti · direct", Fmt.details(t))
    }

    @Test fun stoppingTrainCountsStops() {
        val t = board().first { it.id == "stopping1" }
        assertEquals(6, t.stops)
        assertEquals(58, t.durationMin)
        assertEquals("P3 · On time · LNR · 6 stops", Fmt.details(t))
    }

    @Test fun lateTrainUsesLiveTimes() {
        val t = board().first { it.id == "late1" }
        assertEquals(Status.LATE, t.status)
        assertEquals(7, t.delayMin)
        assertEquals("08:01", Fmt.dep(t))
        assertEquals(39, t.durationMin) // 08:01 → 08:40
        assertEquals("P4 · 7 min late (07:54) · Avanti · 1 stop", Fmt.details(t))
    }

    @Test fun veryLateTrain() {
        val t = board().first { it.id == "verylate1" }
        assertEquals(43, t.delayMin)
        assertEquals(34, t.durationMin) // 07:29 → 08:03
    }

    @Test fun cancelledTrain() {
        val t = board().first { it.id == "cancelled1" }
        assertEquals(Status.CANCELLED, t.status)
        assertNull(t.platform)
        assertNull(t.durationMin)
        assertEquals("Cancelled · Avanti", Fmt.details(t))
    }

    @Test fun lateWithoutEstimateUsesScheduledTimes() {
        val t = board().first { it.id == "noestimate1" }
        assertEquals(Status.LATE_NO_ESTIMATE, t.status)
        assertEquals("08:05", Fmt.dep(t))
        assertEquals(34, t.durationMin) // scheduled 08:05 → 08:39
        assertEquals("P– · Delayed · LNR · 1 stop", Fmt.details(t))
    }

    // ---- midnight -------------------------------------------------------------------------------------------

    @Test fun journeyCrossingMidnight() {
        val json = """{"generatedAt":"2027-01-04T23:40:00+00:00","trainServices":[{"std":"23:50","etd":"On time",
            "operator":"Avanti West Coast","serviceID":"late-night","subsequentCallingPoints":[{"callingPoint":[
            {"crs":"EUS","st":"00:25","et":"On time"}]}]}]}"""
        val t = LdbParser.parse(json, Direction.TO_LONDON, at(2027, 1, 4, 23, 40)).single()
        assertEquals(35, t.durationMin)
    }

    @Test fun boardAfterMidnightKeepsEarlyTrainsToday() {
        // Generated at 00:10: a 00:30 train is today, not yesterday.
        val dep = LdbParser.resolve(LocalTime.of(0, 30), at(2027, 1, 5, 0, 10))
        assertEquals(at(2027, 1, 5, 0, 30).toInstant().toEpochMilli(), dep)
        // Generated at 23:55: a 23:40 train (running late) is still today.
        val dep2 = LdbParser.resolve(LocalTime.of(23, 40), at(2027, 1, 4, 23, 55))
        assertEquals(at(2027, 1, 4, 23, 40).toInstant().toEpochMilli(), dep2)
    }

    // ---- merge ----------------------------------------------------------------------------------------------

    @Test fun mergeDropsDuplicatesAndLeftTrainsAndSortsByExpected() {
        val all = board()
        val now = at(2027, 1, 4, 7, 40).toInstant().toEpochMilli()
        val merged = FetchPlan.merge(listOf(all.take(4), all.drop(2)), now)
        // 07:32 has left; the very late 06:46 (expected 07:29) has left too.
        assertEquals(listOf("stopping1", "late1", "cancelled1", "noestimate1"), merged.map { it.id })
    }

    @Test fun veryLateTrainSortsWhereItWillLeave() {
        val now = at(2027, 1, 4, 7, 26).toInstant().toEpochMilli()
        val merged = FetchPlan.merge(listOf(board()), now)
        assertEquals("verylate1", merged.first().id) // 07:29 expected, before 07:32
    }

    @Test fun capDetection() {
        val q = FetchPlan.app(Direction.TO_LONDON)
        val nine = List(9) { board().first() }
        assertTrue(FetchPlan.hitCap(q, listOf(nine, emptyList(), emptyList(), emptyList(), emptyList())))
        // The last call (119-minute window) is expected to be full.
        assertFalse(FetchPlan.hitCap(q, listOf(emptyList(), emptyList(), emptyList(), emptyList(), nine)))
    }

    @Test fun appPlanStaysWithinDocumentedLimits() {
        FetchPlan.app(Direction.TO_MK).forEach {
            assertTrue(it.offset in 0..119); assertTrue(it.window in 1..119); assertTrue(it.rows in 1..9)
        }
    }

    // ---- direction ------------------------------------------------------------------------------------------

    @Test fun automaticDirection() {
        assertEquals(Direction.TO_LONDON, DirectionPolicy.automatic(at(2027, 1, 4, 7, 0)))
        assertEquals(Direction.TO_LONDON, DirectionPolicy.automatic(at(2027, 1, 4, 11, 59)))
        assertEquals(Direction.TO_MK, DirectionPolicy.automatic(at(2027, 1, 4, 12, 0)))
        assertEquals(Direction.TO_MK, DirectionPolicy.automatic(at(2027, 1, 4, 23, 59)))
    }

    @Test fun swapLastsUntilNextSwitch() {
        val morning = at(2027, 1, 4, 8, 0)
        val o = DirectionPolicy.swap(morning, null)!!
        assertEquals(Direction.TO_MK, DirectionPolicy.current(morning, o))
        assertEquals(Direction.TO_MK, DirectionPolicy.current(at(2027, 1, 4, 11, 59), o))
        // At 12:00 automatic takes over (which is also TO_MK), and at 07:00 next day it's TO_LONDON again.
        assertEquals(at(2027, 1, 4, 12, 0).toInstant().toEpochMilli(), o.untilMs)
        assertEquals(Direction.TO_LONDON, DirectionPolicy.current(at(2027, 1, 5, 7, 0), o))
    }

    @Test fun eveningSwapExpiresAtMidnight() {
        val evening = at(2027, 1, 4, 18, 0)
        val o = DirectionPolicy.swap(evening, null)!!
        assertEquals(Direction.TO_LONDON, DirectionPolicy.current(evening, o))
        assertEquals(at(2027, 1, 5, 0, 0).toInstant().toEpochMilli(), o.untilMs)
    }

    @Test fun swappingTwiceGoesBackToAutomatic() {
        val t = at(2027, 1, 4, 8, 0)
        val o = DirectionPolicy.swap(t, null)
        assertNull(DirectionPolicy.swap(t, o))
    }

    // ---- sample data ----------------------------------------------------------------------------------------

    @Test fun sampleRespectsWindowsAndCap() {
        val now = at(2027, 1, 4, 7, 26).toInstant().toEpochMilli()
        val src = SampleSource { now }
        val plan = FetchPlan.app(Direction.TO_LONDON)
        val results = plan.map { src.trains(it) }
        results.forEach { assertTrue(it.size <= 9) }
        assertFalse("a 30-minute window hit the cap", FetchPlan.hitCap(plan, results))
        val merged = FetchPlan.merge(results, now)
        assertTrue("got ${merged.size}", merged.size >= 18)
        // Reaches beyond 3 hours.
        assertTrue(merged.last().scheduledDep - now > 3 * 3_600_000L)
    }

    // ---- safety ---------------------------------------------------------------------------------------------

    @Test fun lateWithoutEstimateStaysPastItsScheduledTime() {
        val t = board().first { it.id == "noestimate1" } // due 08:05, "Delayed"
        assertFalse(t.hasLeft(at(2027, 1, 4, 8, 20).toInstant().toEpochMilli()))
        assertTrue(t.hasLeft(at(2027, 1, 4, 8, 36).toInstant().toEpochMilli()))
    }

    @Test fun rowLeavesThirtySecondsAfterExpectedDeparture() {
        val t = board().first { it.id == "late1" } // expected 08:01
        val dep = at(2027, 1, 4, 8, 1).toInstant().toEpochMilli()
        assertFalse(t.hasLeft(dep + 29_000))
        assertTrue(t.hasLeft(t.leavesAt))
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesPlainHttp() {
        LdbHttpSource("http://example.invalid/api", "key")
    }

    @Test fun misconfiguredSourceFailsAsKeyProblem() = kotlinx.coroutines.test.runTest {
        val e = runCatching { MisconfiguredSource("bad").board(FetchPlan.tile(Direction.TO_MK).first()) }.exceptionOrNull()
        assertEquals(ErrorKind.KEY, (e as ApiException).kind)
    }

    @Test fun garbageResponseIsAnErrorNotACrash() {
        val e = runCatching { LdbParser.parse("<html>Service unavailable</html>", Direction.TO_LONDON, at(2027, 1, 4, 7, 0)) }
        assertTrue(e.isFailure) // Repository maps this to "National Rail unavailable"
    }

    @Test fun emptyBoardIsEmptyList() {
        assertTrue(LdbParser.parse("""{"generatedAt":"2027-01-04T07:00:00+00:00"}""", Direction.TO_LONDON, at(2027, 1, 4, 7, 0)).isEmpty())
    }
}
