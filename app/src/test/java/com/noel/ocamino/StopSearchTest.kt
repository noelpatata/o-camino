package com.noel.ocamino

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class StopSearchTest {
    private val net = Network.parse(File("src/main/assets/red.json").readText())

    @Test fun combiningMarksAloneAreNotStopNames() {
        val query = "\u0301 \u0303"
        assertTrue(net.searchStops(query).isEmpty())
        assertTrue(Known.first(query, emptyList()).isEmpty())
        assertTrue(net.searchStops("Ho\u0301rreo").any { it.id == 691 })
    }

    @Test fun stopCodeSearchHandlesPaddingAndNonLatinDigits() {
        assertTrue(net.searchStops("000000").isEmpty())
        assertEquals(321, net.searchStops("000321").first().id)
        assertEquals(321, net.searchStops("٠٠٠٣٢١").first().id)
    }

    @Test fun nearbyStopsInOppositeDirectionsKeepTheirNumbersAndDistances() {
        val start = requireNotNull(net.stop(181))
        val nearby = net.nearest(start.lat, start.lon, max = 2)
        assertEquals(
            listOf("Parada 181 · a menos de 10 m", "Parada 182 · a 21 m"),
            nearby.map { (stop, meters) -> stopLocation(stop.id, meters) },
        )
        assertEquals("Parada 181", stopLocation(start.id, null))
    }

    @Test fun airportShortcutAndSavedRoutesUseTheTerminalStop() {
        val airport = Known.first("aeroporto", emptyList()).first()
        val terminal = requireNotNull(net.stop(321))
        assertTrue(distanceM(terminal.lat, terminal.lon, airport.lat, airport.lon) < 50)
        val old = airport.copy(lat = 42.89633, lon = -8.41514)
        val other = old.copy(name = "Otra dirección")
        val saved = listOf(SavedRoute(old, other), SavedRoute(null, old))
        assertEquals(
            listOf(SavedRoute(airport, other), SavedRoute(null, airport)),
            SavedRoutes.parse(SavedRoutes.write(saved)),
        )
    }
}
