package com.noel.ocamino

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

class PlanPagesTest {
    private val start = LocalTime.of(20, 50)
    private val first = Trip("20:58", "21:13", 15, emptyList())
    private val next = Trip("21:10", "21:25", 15, emptyList())
    private val available = Result.success(Plan(listOf(first), "20:59"))
    private val offline = Result.failure<Plan>(IOException())
    private val initial = PlanPages().refreshed(start, available)

    @Test fun aFailedPageKeepsTheTripAndCanRetryTheSameCursor() {
        val loading = initial.requestMore("20:59")
        assertTrue(loading.loadingMore)
        assertSame(loading, loading.requestMore("20:59"))
        val failed = loading.receivedMore("20:59", offline)
        assertTrue(failed.failed)
        assertFalse(failed.loadingMore)
        assertEquals(initial.trips, failed.trips)
        assertEquals("20:59", failed.later)
        val retry = failed.requestMore("20:59")
        assertFalse(retry.failed)
        val response = Result.success(Plan(listOf(first, next), "21:11"))
        val combined = retry.receivedMore("20:59", response)
        assertEquals(listOf(first, next), combined.trips)
        assertEquals("21:11", combined.later)
        assertSame(combined, combined.requestMore("20:59"))
        assertSame(combined, combined.receivedMore("20:59", response))
    }

    @Test fun anOldPollOrPageCannotReplaceTheCurrentResults() {
        val loading = initial.requestMore("20:59")
        assertSame(loading, loading.refreshed(start, Result.success(Plan(emptyList(), null))))
        assertSame(loading, loading.receivedMore("20:58", offline))
        val freshSearch = PlanPages()
        assertSame(freshSearch, freshSearch.receivedMore("20:59", available))
        val finished = loading.receivedMore("20:59", Result.success(Plan(emptyList(), null)))
        assertEquals(initial.trips, finished.trips)
        assertNull(finished.later)
        assertFalse(finished.loadingMore)
        assertSame(finished, finished.refreshed(start, offline))
    }

    @Test fun anUnavailableRefreshIsDifferentFromNoTrips() {
        val failed = PlanPages().refreshed(start, offline)
        assertNull(failed.trips)
        assertTrue(failed.failed)
        assertEquals(initial, failed.refreshed(start, available))
        assertEquals(initial.trips, initial.refreshed(start, offline).trips)
        val none = initial.refreshed(start, Result.success(Plan(emptyList(), null)))
        assertFalse(none.failed)
        assertEquals(emptyList<Trip>(), none.trips)
    }

    @Test fun failedRefreshCannotConfirmAnEmptyListOrRecommendAnOldTrip() {
        val none = initial.refreshed(start, Result.success(Plan(emptyList(), null)))
        assertTrue(none.confirmedEmpty)
        assertFalse(none.refreshed(start, offline).confirmedEmpty)
        assertTrue(initial.recommendFirst)
        val failed = initial.refreshed(start, offline)
        assertEquals(initial.trips, failed.trips)
        assertFalse(failed.recommendFirst)
        assertFalse(initial.requestMore("20:59").recommendFirst)
        assertTrue(failed.refreshed(start, available).recommendFirst)
    }

    @Test fun aRestoredGpsOriginSharesTheRejectionAcrossScreensForOneDay() = runBlocking {
        val live = LiveStore()
        val day = LocalDate.now(Api.MADRID)
        val origin = 42.896 to -8.415
        val saved = PlanRequest(origin, Place("Hórreo", "", 42.87065, -8.54592))
        live.plans[saved] = Live(available.getOrThrow())
        live.planFrom(origin, day) { Result.failure(Api.NoStopsNearOrigin()) }
        assertTrue(live.needsOrigin(saved))
        assertNull(live.plans[saved])
        val restored = live.planFrom(origin, day) { error("Same GPS fix must not request again") }
        assertTrue(PlanPages().refreshed(start, restored).needsOrigin)
        val other = 42.892 to -8.422
        assertTrue(live.planFrom(other, day) { offline }.isFailure)
        assertTrue(live.planFrom(other, day) { available }.isSuccess)
        assertTrue(live.planFrom(origin, day.plusDays(1)) { available }.isSuccess)
    }

    @Test fun paginationOnlyMovesForwardWithinTheMadridDay() {
        // STELA 000321 to 000691, 30 December 23:20 and 31 December 00:00.
        fun page(at: String, cursor: String?) = PlanPages().refreshed(
            LocalTime.parse(at), Result.success(Plan(emptyList(), cursor)),
        )
        val late = page("23:20", "23:31")
        assertEquals("23:31", late.later)
        for (invalid in listOf(null, "", "23:31", "23:30", "00:31", "24:00", "23:60", "bad")) {
            val result = late.requestMore("23:31").receivedMore("23:31", Result.success(Plan(emptyList(), invalid)))
            assertNull(result.later)
        }
        assertNull(page("23:55", "00:31").later)
        assertEquals("00:31", page("00:00", "00:31").later)
    }

    @Test fun expiredOrFailedEstimatesAreNotLiveEvenIfTheClockStillMatches() {
        val now = Instant.parse("2026-12-30T22:55:00Z").toEpochMilli() // 23:55 Madrid
        val bus = Leg(2, "Hórreo", 321, "Aeroporto", "Hórreo", "00:02", "00:20", 18, 0, 2)
        val live = LiveStore()
        val reading = Live(listOf(Arrival(2, 7)), now)
        live.stops[321] = reading
        assertEquals(7, liveMinutes(bus, live, now))
        assertNull(liveMinutes(bus, live, now + 60_000))
        live.stops[321] = reading.copy(failed = true)
        assertNull(liveMinutes(bus, live, now))
    }
}
