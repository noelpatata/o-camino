package com.noel.ocamino

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.time.Instant

class BoardingOccurrenceTest {
    private val net = Network.parse(File("src/main/assets/red.json").readText())
    private val now = Instant.parse("2026-12-30T06:00:00Z").toEpochMilli() // 07:00 in Madrid
    private val live = LiveStore()

    private fun leg(line: Int, route: Int, from: Int, to: Int, count: Int) =
        Leg(line, "", from, net.stop(from)!!.name, net.stop(to)!!.name, "07:04", "07:06", 2, 0, count, route, to)

    @Test fun viaEdisonHasTwoVisitsButTheOneStopTripOnlyBoardsOnTheSecond() {
        val line = net.line(1)!!
        val route = line.routes.single { it.id == 5 }
        val dir = line.dirs.indexOfFirst { route in it }
        val visits = route.stops.indices.filter { route.stops[it] == 641 }
        assertEquals(listOf(20, 51), visits)
        val short = leg(1, 5, 641, 642, 1)
        assertEquals(51, route.visitIndex(641, short))
        assertEquals(20, route.visitIndex(641, short.copy(stops = 32)))
        assertNull(route.visitIndex(641, short.copy(stops = 2)))
        assertNull(route.visitIndex(641, short.copy(routeId = 3)))
        assertNull(route.visitIndex(641))
        live.stops[641] = Live(listOf(Arrival(1, 4)), now)
        assertEquals(listOf(null, 4), visits.map { line.minutesAtVisit(route, it, dir, short, live, now) })
        for (i in visits) assertNull(line.minutesAtVisit(route, i, dir, null, live, now))
    }

    @Test fun aLoopHasOneBoardingAtItsFirstAndLastPole() {
        val line = net.line(22)!!
        val route = line.routes.single()
        val pole = route.stops.first()
        assertEquals(pole, route.stops.last())
        assertEquals(0, route.visitIndex(pole))
        live.stops[pole] = Live(listOf(Arrival(22, 4)), now)
        assertEquals(4, line.minutesAtVisit(route, 0, 0, null, live, now))
        assertNull(line.minutesAtVisit(route, route.stops.lastIndex, 0, null, live, now))
    }

    @Test fun bothDirectionsServeTheSharedCasasNovasSegment() {
        val line = net.line(9)!!
        assertNull(line.directionAt(179))
        live.stops[179] = Live(listOf(Arrival(9, 4)), now)
        for ((dir, routes) in line.dirs.withIndex()) {
            val route = routes.single()
            val i = route.stops.indexOf(179)
            assertEquals(listOf(179, 615, 180), route.stops.subList(i, i + 3))
            val planned = leg(9, route.id, 179, 615, 1)
            assertEquals(4, line.minutesAtVisit(route, i, dir, planned, live, now))
            assertNull(line.minutesAtVisit(route, i, dir, null, live, now))
            assertNull(line.minutesAtVisit(route, i, dir, planned.copy(leaves = "07:24"), live, now))
            assertNull(line.minutesAtVisit(route, i, dir, leg(9, 18, 179, 104, 3), live, now))
        }
    }
}
