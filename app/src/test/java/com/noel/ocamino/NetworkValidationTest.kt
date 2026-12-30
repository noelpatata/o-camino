package com.noel.ocamino

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.osmdroid.util.GeoPoint
import java.io.File

class NetworkValidationTest {
    private val ring = """
        {"v":1,"stops":[[1,"A",42.88,-8.54,[1]],[2,"B",42.89,-8.54,[1]]],
         "lines":[{"id":1,"code":"C1","name":"Loop","bg":"#334455",
                   "routes":[{"id":8,"name":"A - B - A","stops":[1,2,1],"shape":""}]}]}
    """.trimIndent()

    private fun rejected(change: (stops: JSONArray, lines: JSONArray, routes: JSONArray) -> Unit) {
        val root = JSONObject(ring)
        val lines = root.getJSONArray("lines")
        change(root.getJSONArray("stops"), lines, lines.getJSONObject(0).getJSONArray("routes"))
        assertThrows(IllegalArgumentException::class.java) { Network.parse(root.toString()) }
    }

    @Test fun aCircularKeepsBothVisitsEvenWithoutAStreetShape() {
        val route = Network.parse(ring).lines.single().routes.single()
        assertEquals(listOf(1, 2, 1), route.stops)
        assertEquals(3, route.path.stopM.size)
        assertEquals(0.0, route.path.stopM.first(), 0.001)
        assertEquals(route.path.total, route.path.stopM.last(), 0.001)
    }

    @Test fun airportStopKeepsMapFocusWhenTheStationGpsFixReturns() {
        val net = Network.parse(File("src/main/assets/red.json").readText())
        val route = requireNotNull(net.line(2)).routes.single { it.id == 20 }
        val airport = requireNotNull(net.stop(321)).let { GeoPoint(it.lat, it.lon) }
        val station = requireNotNull(net.stop(691)).let { GeoPoint(it.lat, it.lon) }
        assertEquals(airport, mapFocus(net, route, 321, null))
        assertEquals(airport, mapFocus(net, route, 321, station))
        assertEquals(station, mapFocus(net, route, null, station))
        assertEquals(station, mapFocus(net, null, null, station))
    }

    @Test fun rejectsBrokenReferencesAndConflictingIdentifiersBeforeRendering() {
        rejected { _, _, routes -> routes.remove(0) }
        rejected { _, _, routes -> routes.getJSONObject(0).put("stops", JSONArray("[1]")) }
        rejected { _, _, routes -> routes.getJSONObject(0).put("stops", JSONArray("[1,99]")) }
        rejected { stops, _, _ -> stops.getJSONArray(0).put(4, JSONArray("[99]")) }
        rejected { stops, _, _ -> stops.put(stops.getJSONArray(0)) }
        rejected { _, lines, _ -> lines.put(lines.getJSONObject(0)) }
        rejected { _, _, routes -> routes.put(routes.getJSONObject(0)) }
        rejected { stops, _, _ -> stops.getJSONArray(0).put(2, 180.0) }
    }

    @Test fun malformedShapesNeverReachLazyRoutePaths() {
        for (bad in listOf("?", "_", " _", "_______??", "????")) {
            rejected { _, _, routes -> routes.getJSONObject(0).put("shape", bad) }
        }
    }

    @Test fun anIncompleteOrDamagedCacheCanBeReplacedImmediately() {
        val file = File.createTempFile("network", ".json")
        try {
            for (invalid in listOf(ring, "{")) {
                file.writeText(invalid)
                assertNull(Network.readCache(file))
                assertTrue(System.currentTimeMillis() - file.lastModified() >= 86_400_000L)
            }
            file.writeText(File("src/main/assets/red.json").readText())
            assertEquals(20, Network.readCache(file)!!.lines.size)
        } finally {
            file.delete()
        }
    }

    @Test fun projectionAndDistanceUseTheSameRemainingStreetSegment() {
        val a = GeoPoint(42.88, -8.54)
        val b = GeoPoint(42.89, -8.54)
        val path = RoutePath(listOf(a, a, b), emptyList())
        val limit = path.total * 0.75
        val snap = path.snap(path.pointAt(path.total * 0.25), from = limit)!!
        assertEquals(limit, snap.m, 0.001)
        assertEquals(path.total * 0.5, snap.off, 0.001)
        assertNull(path.snap(b, from = path.total + 1))
    }
}
