package com.noel.ocamino

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Instant

class SourceAgeTest {
    private fun epoch(utc: String) = Instant.parse(utc).toEpochMilli()
    private val now = epoch("2026-12-30T23:00:00Z") // Madrid midnight

    private fun feed(vehicles: Boolean, vararg times: String?): String {
        val rows = JSONArray()
        times.forEachIndexed { i, time ->
            val row = JSONObject().put("codigoLinea", i + 1)
            if (vehicles) {
                row.put("latitud", 42.89).put("longitud", -8.42).put("fechaPosicion", time)
            } else {
                row.put("codigoParada", "000321").put("minutos", 40).put("fechaTiempos", time)
            }
            rows.put(row)
        }
        val key = if (vehicles) "vehiculos" else "tiempos"
        return JSONObject().put("data", JSONObject().put(key, rows)).toString()
    }

    @Test fun filterPerReadingAcrossMadridMidnightWithoutRecalculatingMinutes() {
        val times = arrayOf(
            "2026-12-30T23:56:59.999", "2026-12-30T23:57:00", "2026-12-30T23:57:55",
            "2026-12-31T00:01:00", "2026-12-31T00:01:00.001", "?", null,
        )
        val lines = listOf(2, 3, 4)
        assertEquals(lines.map { 321 to Arrival(it, 40) }, Api.parseArrivals(feed(false, *times), now))
        val buses = Api.parseVehicles(feed(true, *times), now)
        assertEquals(lines, buses.map { it.line })
        assertEquals(listOf(now - 180_000L, now - 125_000L, now + 60_000L), buses.map { it.fixAt })
    }

    @Test fun emptyIsSuccessfulButStaleAndInvalidAreDistinctFailures() {
        assertTrue(Api.parseArrivals(feed(false), now).isEmpty())
        assertTrue(Api.parseVehicles(feed(true), now).isEmpty())
        for (time in listOf("2026-12-30T23:56:59", "2026-12-31T00:01:01")) {
            assertThrows(IOException::class.java) { Api.parseArrivals(feed(false, time), now) }
            assertThrows(IOException::class.java) { Api.parseVehicles(feed(true, time), now) }
        }
        assertThrows(JSONException::class.java) { Api.parseArrivals(feed(false, null, "?"), now) }
        assertThrows(JSONException::class.java) { Api.parseVehicles(feed(true, null, "?"), now) }
    }

    @Test fun mixedBatchKeepsGoodPredictionsAndDistinguishesRejectedStopsFromEmptyOnes() {
        val fresh = "2026-12-31T00:00:00"
        val stale = "2026-12-30T23:56:59"
        val payload = JSONObject(feed(false))
        val rows = payload.getJSONObject("data").getJSONArray("tiempos")
        fun add(stop: Int, time: String, minutes: Int?) {
            rows.put(JSONObject().put("codigoParada", Api.code(stop)).put("codigoLinea", "000006")
                .put("fechaTiempos", time).put("minutos", minutes))
        }
        val empty = emptyList<Arrival>()
        val stops = listOf(321, 322, 323, 324, 325)
        add(321, stale, 0)
        add(322, fresh, null)
        add(323, "?", 1)
        // Omitted stops are genuinely empty even when every reported stop has unusable data.
        assertEquals(mapOf(324 to empty, 325 to empty), Api.parseStopArrivals(payload.toString(), stops, now))
        add(325, stale, 0)
        add(325, fresh, 7)
        val result = Api.parseStopArrivals(payload.toString(), stops, now)
        assertEquals(mapOf(324 to empty, 325 to listOf(Arrival(6, 7))), result)
    }

    @Test fun repeatedHourUsesTheOccurrenceClosestToReceipt() {
        val time = "2026-10-25T02:30:00"
        for (at in listOf(epoch("2026-10-25T00:30:00Z"), epoch("2026-10-25T01:30:00Z"))) {
            assertEquals(at, Api.parseVehicles(feed(true, time), at + 10_000L).single().fixAt)
            assertEquals(40, Api.parseArrivals(feed(false, time), at + 10_000L).single().second.minutes)
        }
    }

    @Test fun nonexistentSpringTimeIsNotShiftedForwardToNow() {
        val skipped = "2026-03-29T02:30:00"
        val valid = "2026-03-29T03:30:00"
        val at = epoch("2026-03-29T01:30:00Z")
        assertEquals(2, Api.parseVehicles(feed(true, skipped, valid), at).single().line)
        assertEquals(2, Api.parseArrivals(feed(false, skipped, valid), at).single().second.line)
    }

    @Test fun savedOperatorResponsesRemainReadableAndExpireOnlyWhenUsedLive() {
        val stops = javaClass.getResource("/arrivals.json")!!.readText()
        val buses = javaClass.getResource("/vehicles.json")!!.readText()
        val receipt = epoch("2026-12-29T19:47:00Z")
        assertEquals(Api.parseArrivals(stops), Api.parseArrivals(stops, receipt))
        assertEquals(Api.parseVehicles(buses), Api.parseVehicles(buses, receipt))
        assertThrows(IOException::class.java) { Api.parseArrivals(stops, now) }
        assertThrows(IOException::class.java) { Api.parseVehicles(buses, now) }
    }
}
