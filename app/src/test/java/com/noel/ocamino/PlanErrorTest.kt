package com.noel.ocamino

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime

class PlanErrorTest {
    // STELA 422 for the old airport coordinates on 30 December 2026 at 23:20.
    private val airport = """{"code":"timebus_origen_sin_paradas","message":"No hay paradas cerca del origen.","data":{"status":422}}"""
    private val at = LocalTime.of(23, 20)
    private val rejected = Result.failure<Plan>(Api.responseError(422, airport))
    private val found = Result.success(Plan(listOf(Trip("23:30", "23:48", 18, emptyList())), "23:31"))

    @Test fun onlyTheConfirmedPlannerCodeAndStatusRequireAnotherOrigin() {
        val failure = PlanPages().refreshed(at, rejected)
        assertTrue(failure.failed)
        assertTrue(failure.needsOrigin)
        assertNull(failure.trips)
        assertSame(failure, failure.refreshed(at, found))
        // A different start gets its own page state.
        val changed = PlanPages().refreshed(at, found)
        assertFalse(changed.needsOrigin)
        assertEquals("23:31", changed.later)
    }

    @Test fun unknownAndUnreadableErrorsStayRetryable() {
        for ((status, body) in listOf(
            503 to airport, 422 to null, 422 to "<html>error</html>", 422 to "{}",
            422 to """{"code":"other","message":"timebus_origen_sin_paradas"}""",
        )) {
            val error = Api.responseError(status, body)
            assertEquals("HTTP $status", error.message)
            val failure = PlanPages().refreshed(at, Result.failure(error))
            assertTrue(failure.failed)
            assertFalse(failure.needsOrigin)
            assertFalse(failure.refreshed(at, found).failed)
        }
    }

    @Test fun rejectedRefreshOrPageKeepsPreviousTripsAndBlocksMoreRequests() {
        val results = PlanPages().refreshed(at, found)
        val loading = results.requestMore("23:31")
        assertSame(loading, loading.receivedMore("23:30", rejected))
        for (state in listOf(results.refreshed(at, rejected), loading.receivedMore("23:31", rejected))) {
            assertEquals(results.trips, state.trips)
            assertTrue(state.needsOrigin)
            assertFalse(state.loadingMore)
            assertSame(state, state.requestMore("23:31"))
        }
    }
}
