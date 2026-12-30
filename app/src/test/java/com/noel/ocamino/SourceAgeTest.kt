package com.noel.ocamino

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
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
        val timestamps = listOf(now - 180_000L, now - 125_000L, now + 60_000L)
        val arrivals = lines.zip(timestamps) { line, at -> 321 to Arrival(line, 40, at) }
        assertEquals(arrivals, Api.parseArrivals(feed(false, *times), now))
        val buses = Api.parseVehicles(feed(true, *times), now)
        assertEquals(lines, buses.map { it.line })
        assertEquals(timestamps, buses.map { it.fixAt })
    }

    @Test fun airportReadingExpiresBetweenPolls() {
        // STELA's 06:35:08 response for stop 321 was already 176 seconds old in Madrid.
        val received = epoch("2026-12-30T05:35:08Z")
        val raw = """{"data":{"tiempos":[
            {"codigoParada":"000321","codigoLinea":"000002","minutos":2,"fechaTiempos":"2026-12-30T06:32:12"}
        ]}}"""
        val reading = Live(Api.parseStopArrivals(raw, listOf(321), received).getValue(321), received)
        val expected = listOf(Arrival(2, 2, received - 176_000L))
        assertEquals(expected, reading.freshArrivals(received))
        assertEquals(expected, reading.freshArrivals(received + 4_000L))
        assertNull(reading.freshArrivals(received + 4_001L))
        assertNull(reading.freshArrivals(received + 5_000L))
    }

    @Test fun cachedReadingsExpireIndividuallyAndStillRespectPollAge() {
        val times = arrayOf("2026-12-30T23:57:04", "2026-12-31T00:00:00")
        val predictions = Api.parseStopArrivals(feed(false, *times), listOf(321, 322), now)
        val arrivals = Live(predictions.getValue(321), now)
        assertEquals(listOf(Arrival(2, 40, now)), arrivals.freshArrivals(now + 5_000L))
        assertNull(arrivals.copy(failed = true).freshArrivals(now))
        assertNull(arrivals.freshArrivals(now + 60_000L))
        assertEquals(emptyList<Arrival>(), Live(predictions.getValue(322), now).freshArrivals(now + 5_000L))

        val net = Network.parse(File("src/main/assets/red.json").readText())
        val vehicles = Api.parseVehicles(feed(true, *times), now)
        val buses = Live(LiveStore().follow(net, vehicles, emptyList()), now)
        assertEquals(vehicles, buses.freshBuses(now + 4_000L)?.map { it.v })
        assertEquals(listOf(vehicles.last()), buses.freshBuses(now + 5_000L)?.map { it.v })
        assertNull(buses.copy(data = buses.data?.take(1)).freshBuses(now + 5_000L))
        assertNull(buses.copy(failed = true).freshBuses(now))
        assertNull(buses.freshBuses(now + 60_000L))
        assertEquals(emptyList<Bus>(), buses.copy(data = emptyList()).freshBuses(now))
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
        assertEquals(mapOf(324 to empty, 325 to listOf(Arrival(6, 7, now))), result)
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

    @Test fun expiryKeepsOtherLinesAndDoesNotConfuseUnavailableWithNoDepartures() {
        val live = LiveStore()
        val old = Arrival(2, 4, now - 176_000L)
        val recent = Arrival(24, 32, now - 10_000L)
        live.stops[1] = Live(listOf(old, recent), now)
        live.stops[2] = Live(listOf(old), now)
        live.stops[3] = Live(emptyList(), now)
        live.expireReadings(now + 5_000L)
        assertEquals(Live(listOf(recent), now), live.stops[1])
        assertEquals(Live<List<Arrival>>(null, now, failed = true), live.stops[2])
        assertEquals(Live(emptyList<Arrival>(), now), live.stops[3])
        live.expireReadings(now + 60_000L)
        assertTrue(live.stops.values.all { it.failed && it.data == null })
    }

    @Test fun matchTheDepartureAtReceiptAcrossMinuteAndDaylightSavingBoundaries() {
        val live = LiveStore()
        val trip = Leg(2, "Aeropuerto", 691, "Hórreo", "Aeropuerto", "21:04", "21:22", 18, 0, 2, 21, 321)
        val poll = epoch("2026-12-30T19:47:59Z")
        live.stops[691] = Live(listOf(Arrival(2, 11)), poll)
        // 20:58 at the stop, six minutes before this trip, even after the clock reads 20:48.
        assertNull(liveMinutes(trip, live, poll))
        assertNull(liveMinutes(trip, live, poll + 2_000L))
        assertEquals(11, liveMinutes(trip.copy(leaves = "21:03"), live, poll + 2_000L))
        val spring = epoch("2026-03-29T00:58:00Z")
        live.stops[691] = Live(listOf(Arrival(2, 4)), spring)
        assertEquals(4, liveMinutes(trip.copy(leaves = "03:02"), live, spring))
    }
}
