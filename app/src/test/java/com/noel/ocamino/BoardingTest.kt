package com.noel.ocamino

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant

class BoardingTest {
    private val net = Network.parse(File("src/main/assets/red.json").readText())

    @Test fun aReturnBusDoesNotProvideAnEtaAtTheEndOfTheOutboundTrip() {
        val line = requireNotNull(net.line(2))
        val outbound = line.routes.single { it.id == 20 }
        val inbound = line.routes.single { it.id == 21 }
        assertTrue(outbound.canBoardAt(321))
        assertFalse(outbound.canBoardAt(691))
        assertTrue(inbound.canBoardAt(691))
        assertFalse(inbound.canBoardAt(321))
        assertEquals(1, line.directionAt(691))
        assertEquals(0, line.directionAt(321))
    }

    @Test fun boardingAtTheStartOfALoopStillWorks() {
        val loop = requireNotNull(net.line(22)).routes.first()
        assertEquals(loop.stops.first(), loop.stops.last())
        assertTrue(loop.canBoardAt(loop.stops.first()))
    }

    @Test fun afterTheNovalBranchEndsThereIsStillABusToVilamaior() {
        val line = requireNotNull(net.line(6))
        val routes = line.dirs.single { d -> d.any { it.id == 31 } }
        val selected = routes.single { it.id == 31 }
        // The 20:45 trip is the last from Os Tilos to Noval. The 21:00 on route 33
        // leaves from the same end and also passes Hórreo (691).
        val times = mapOf(31 to listOf(1245), 33 to listOf(1200, 1260), 35 to listOf(1230))
        val other = nextVariant(routes, selected, 691, times, 1246)
        assertEquals(33, other?.first?.id)
        assertEquals(1260, other?.second)
        assertNull(nextVariant(routes, selected, 691, times, 1246, toStop = 319))
        assertNull(nextVariant(routes, selected, 691, times, 1261))
        assertNull(nextVariant(routes, selected, 321, times, 1246))
        assertNull(nextVariant(routes, selected, null, emptyMap(), 1246))
    }

    @Test fun aPlannedTripKeepsItsDirectionAndAlightingStop() {
        val plan = Api.parsePlan(javaClass.getResource("/plan.json")!!.readText())
        val leg = plan.trips.first().legs.first { it.line != null }
        val line = requireNotNull(net.line(24))
        assertEquals(11, leg.routeId)
        assertEquals(113, leg.fromStop)
        assertEquals(278, leg.toStop)
        assertEquals(11, line.plannedRoute(leg)?.id)
        assertTrue(line.allBranchesReach(leg))
        assertNull(line.plannedRoute(leg.copy(routeId = 20)))
        assertNull(line.plannedRoute(leg.copy(toStop = 321)))
    }

    @Test fun anEarlierBusOnTheSameBranchIsNotThePlannedDeparture() {
        val plan = Api.parsePlan(javaClass.getResource("/plan.json")!!.readText())
        val bus = plan.trips.first().legs.first { it.line != null }
        val line = requireNotNull(net.line(24))
        val now = Instant.parse("2026-12-29T19:47:00Z").toEpochMilli() // 20:47 in Madrid
        val live = LiveStore()
        assertEquals("21:04", bus.leaves)
        live.stops[113] = Live(listOf(Arrival(24, 0)), now)
        assertNull(line.minutesForTrip(bus, live, now))
        live.stops[113] = Live(listOf(Arrival(24, 17)), now)
        assertEquals(17, line.minutesForTrip(bus, live, now))
        assertNull(line.minutesForTrip(bus, live, now + 60_000))
    }

    @Test fun theNextBusOnALineDoesNotNecessarilyGoToThePlannedDestination() {
        val line = requireNotNull(net.line(6))
        val bus = Leg(6, "Noval", 228, "Ensinanza", "Noval", "20:55", "21:22", 27, 0, 8, 31, 319)
        assertTrue(line.allBranchesReach(bus.copy(toStop = 570)))
        assertFalse(line.allBranchesReach(bus))
        assertFalse(line.allBranchesReach(bus.copy(toStop = 120)))
        assertFalse(line.routes.any { it.canBoardAt(120) })
        val branch = requireNotNull(line.plannedRoute(bus))
        assertEquals(31, branch.id)
        assertNull(line.plannedRoute(bus.copy(fromStop = 120)))
    }
}
