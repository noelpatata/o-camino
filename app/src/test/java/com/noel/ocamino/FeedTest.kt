package com.noel.ocamino

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.osmdroid.util.GeoPoint
import java.io.File
import java.time.LocalTime

/** Against the bundled network and real answers of the feed saved on 29-12-2026. */
class FeedTest {
    private val net = Network.parse(File("src/main/assets/red.json").readText())
    private fun res(name: String) = javaClass.getResource("/$name")!!.readText()
    private fun line(code: String) = net.lines.first { it.code == code }

    @Test fun networkIsComplete() {
        assertEquals(20, net.lines.size)
        assertEquals(757, net.stops.size)
        for (l in net.lines) for (r in l.routes) {
            assertTrue("${l.code} ${r.name}", r.stops.size >= 2)
            assertTrue("${l.code} ${r.name} has unknown stops", r.stops.all { net.stop(it) != null })
        }
    }

    @Test fun linesSplitInTwoWaysAndCircularsDoNot() {
        for (l in net.lines) assertEquals(l.code, l.code.startsWith("C"), l.circular)
    }

    @Test fun airportLineRunsBothWays() {
        assertEquals("Aeropuerto", line("2").from)
        assertEquals("Aeropuerto", line("2").towards(1))
    }

    /** A bus passes the stops in order, and the drawn street goes by each stop. */
    @Test fun stopsLieAlongTheirRoute() {
        val bad = ArrayList<String>()
        for (l in net.lines) for (r in l.routes) {
            val m = r.path.stopM
            for (i in 1 until m.size) assertTrue("${l.code} ${r.name} stop $i goes back", m[i] >= m[i - 1])
            val off = r.stops.mapIndexed { i, s ->
                val p = r.path.pointAt(m[i])
                distanceM(p.latitude, p.longitude, net.stop(s)!!.lat, net.stop(s)!!.lon)
            }
            val far = off.count { it > 80 }
            if (far > off.size / 10) bad += "${l.code} ${r.name}: $far of ${off.size} stops far from the line"
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun polylineRoundTrip() {
        for (l in net.lines) for (r in l.routes) {
            val a = r.path.points
            val b = decodePolyline(encodePolyline(a))
            assertEquals(a.size, b.size)
            a.zip(b).forEach { (x, y) ->
                assertEquals(x.latitude, y.latitude, 1e-9)
                assertEquals(x.longitude, y.longitude, 1e-9)
            }
        }
    }

    @Test fun headingTellsTheTwoWaysOfAStreetApart() {
        val p = RoutePath(listOf(GeoPoint(42.88, -8.54), GeoPoint(42.89, -8.54), GeoPoint(42.88, -8.5401)), emptyList())
        assertTrue(p.snap(GeoPoint(42.885, -8.54005), heading = 0)!!.m < p.total / 2)
        assertTrue(p.snap(GeoPoint(42.885, -8.54005), heading = 180)!!.m > p.total / 2)
        assertNull(p.snap(GeoPoint(42.885, -8.54005), heading = 90))
    }

    @Test fun realBusesLandOnTheirLines() {
        val vs = Api.parseVehicles(res("vehicles.json"))
        val buses = LiveStore().follow(net, vs, emptyList())
        assertEquals(vs.size, buses.size)
        assertEquals("every bus its own id", buses.size, buses.map { it.id }.toSet().size)
        val moving = buses.filter { it.v.kmh > 5 }
        val placed = moving.count { it.route != null }
        assertTrue("$placed of ${moving.size} moving buses on a route", placed >= moving.size * 0.9)
    }

    @Test fun busesKeepTheirIdBetweenReadings() {
        val store = LiveStore()
        val vs = Api.parseVehicles(res("vehicles.json"))
        val a = store.follow(net, vs, emptyList())
        // 5 s later, in another order, each ~30 m on.
        val b = store.follow(net, vs.map { it.copy(lat = it.lat + 0.00027, fixAt = it.fixAt + 5000) }.reversed(), a)
        val same = a.reversed().zip(b).count { (x, y) -> x.id == y.id }
        assertTrue("$same of ${a.size}", same >= a.size - 4) // buses parked together may swap
    }

    @Test fun arrivalsAreRead() {
        val a = Api.parseArrivals(res("arrivals.json"))
        assertTrue(a.size > 50)
        assertTrue(a.all { (s, x) -> net.stop(s) != null && net.line(x.line) != null && x.minutes in 0..300 })
    }

    @Test fun planIsRead() {
        val p = Api.parsePlan(res("plan.json"))
        assertTrue(p.trips.isNotEmpty())
        assertNotNull(p.later)
        val bus = p.trips.flatMap { it.legs }.first { it.line != null }
        assertNotNull(net.line(bus.line!!))
        assertNotNull(net.stop(bus.fromStop!!))
        assertTrue(bus.toName.isNotEmpty())
        val none = Api.parsePlan("""{"itinerarios":[],"siguiente":null}""")
        assertTrue(none.trips.isEmpty())
        assertNull(none.later)
    }

    @Test fun searchForgivesAccentsAndCase() {
        assertTrue(net.searchStops("HORREO").any { it.name.startsWith("Hórreo") })
        assertEquals(277, net.searchStops("277").first().id)
        assertEquals("C4", net.searchLines("c4").first().code)
        assertTrue(net.searchStops("   ").isEmpty())
        assertTrue(net.searchStops("99999999999999").isEmpty())
    }

    @Test fun mainStopsAreDifferentPlaces() {
        val s = net.busiest(4)
        assertEquals(4, s.size)
        for (a in s) for (b in s) if (a !== b) assertTrue(distanceM(a.lat, a.lon, b.lat, b.lon) >= 150)
    }

    @Test fun liveBusMatchesThePlannedOneAcrossMidnight() {
        assertTrue(sameBus(LocalTime.of(20, 50), 12, "21:04"))
        assertFalse(sameBus(LocalTime.of(20, 50), 40, "21:04"))
        assertTrue(sameBus(LocalTime.of(23, 55), 8, "00:02"))
        assertFalse(sameBus(LocalTime.of(20, 50), 5, ""))
    }

    private val station = Place("Estación", "", 42.8706, -8.5459)
    private val hospital = Place("Hospital", "Barcelona, 1", 42.8692, -8.5654)

    @Test fun savedRouteTurnsRoundAtTheOtherEnd() {
        val r = SavedRoute(station, hospital)
        assertEquals(r, r.facing(42.871, -8.546))
        assertEquals(SavedRoute(hospital, station), r.facing(42.869, -8.565))
        assertEquals(r, r.facing(null, null))
        assertEquals(SavedRoute(null, hospital), SavedRoute(null, hospital).facing(42.869, -8.565))
    }

    @Test fun savedRoutesSurviveStorage() {
        val l = listOf(SavedRoute(station, hospital), SavedRoute(null, station))
        assertEquals(l, SavedRoutes.parse(SavedRoutes.write(l)))
    }

    @Test fun knownPlacesComeFirstHoweverTheyAreTyped() {
        fun top(q: String) = Known.first(q, listOf(Place("A Estación de Verdía", "", 0.0, 0.0))).first().name
        assertEquals("Estación de tren y bus", top("estacion"))
        assertEquals("Estación de tren y bus", top("Estación de b"))
        assertEquals("Hospital Clínico", top("clinico"))
        assertEquals("Aeropuerto", top("aeroporto"))
        assertEquals("A Estación de Verdía", top("verdia"))
        assertEquals(4, net.known().size)
    }
}
