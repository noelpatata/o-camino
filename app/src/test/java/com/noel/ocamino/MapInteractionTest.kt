package com.noel.ocamino

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.osmdroid.util.GeoPoint
import java.io.File
import kotlin.math.cos

class MapInteractionTest {
    private val net = Network.parse(File("src/main/assets/red.json").readText())

    @Test fun aNearbyC1BusDoesNotInterceptATapOnTheC2Stop() {
        val stop = requireNotNull(net.stop(152))
        assertEquals(listOf("C2"), net.linesAt(stop).map { it.code })
        val vehicles = Api.parseVehicles(javaClass.getResource("/vehicles.json")!!.readText())
        val vehicle = vehicles.filter { it.line == 21 }.minBy { metres(stop.lat, stop.lon, it.lat, it.lon) }
        val bus = LiveStore().follow(net, listOf(vehicle), emptyList()).single()
        val point = requireNotNull(bus.route).path.pointAt(bus.m)
        // At zoom 16 the C1 badge sits just inside the stop's 24 dp tap area.
        val metresPerDp = 40_075_017 * cos(Math.toRadians(stop.lat)) / (256 * 65536)
        val gap = (metres(stop.lat, stop.lon, point.latitude, point.longitude) / metresPerDp).toFloat()
        assertTrue(gap in 21f..23f)
        val tap = MapTap<String>()
        tap.consider(0f, 5.75f, "Parada 152")
        tap.consider(gap, 13f, bus.line.code)
        assertEquals("Parada 152", tap.selected)
    }

    @Test fun overlappingBadgesFollowPaintOrderButPaddingUsesTheNearestMarker() {
        val tap = MapTap<String>()
        tap.consider(25f, 13f, "Outside")
        assertNull(tap.selected)
        tap.consider(23f, 5.75f, "Stop")
        assertEquals("Stop", tap.selected)
        tap.consider(18f, 13f, "C1")
        tap.consider(20f, 13f, "C2")
        assertEquals("C1", tap.selected)
        tap.consider(2f, 13f, "C3")
        tap.consider(10f, 13f, "C4")
        tap.consider(14f, 13f, "C5")
        assertEquals("C4", tap.selected)
    }

    @Test fun cityMapOnlyFollowsGpsNearTheBusNetwork() {
        assertNull(mapFocus(net, null, null, GeoPoint(40.4168, -3.7038)))
        for (id in listOf(321, 691)) {
            val stop = requireNotNull(net.stop(id))
            val local = GeoPoint(stop.lat, stop.lon)
            assertEquals(local, mapFocus(net, null, null, local))
        }
    }

    @Test fun theSelectedAirportBusKeepsItsDirectionAndVariant() {
        val vehicles = Api.parseVehicles(javaClass.getResource("/vehicles.json")!!.readText())
        val vehicle = vehicles.single { it.line == 2 && it.lat == 42.870668 }
        val bus = LiveStore().follow(net, listOf(vehicle), emptyList()).single()
        val selected = bus.selection()
        assertEquals(1, bus.line.initialDirection(null, null, selected))
        val route = requireNotNull(selected.routeOn(bus.line))
        assertEquals(21, route.id)
        assertTrue(route.canBoardAt(691))
        val invalid = BusSelection(77, 21)
        assertNull(invalid.routeOn(bus.line))
        assertEquals(0, bus.line.initialDirection(null, null, invalid))
    }

    @Test fun aSharedStreetDoesNotChooseTheDestinationOfTheFirstLineSixVariant() {
        val vehicles = Api.parseVehicles(javaClass.getResource("/vehicles.json")!!.readText())
        val vehicle = vehicles.single { it.line == 6 && it.lat == 42.87393416 }
        val bus = LiveStore().follow(net, listOf(vehicle), emptyList()).single()
        assertTrue(requireNotNull(bus.route).id in listOf(31, 33, 35, 36))
        assertEquals(bus.dir, bus.selection().dir)
        assertNull(bus.selection().routeOn(bus.line))
    }
}
