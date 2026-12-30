package com.noel.ocamino

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import java.util.TimeZone

class ServiceDataTest {
    @Test fun oldAndFailedReadingsAreNotLive() {
        val state = Live(listOf(Arrival(6, 1)), 2_000L)
        assertEquals(state.data, state.fresh(2_000))
        assertEquals(state.data, state.fresh(61_999))
        assertNull(state.fresh(62_000))
        assertNull(state.copy(failed = true).fresh(2_001))
        assertNull(state.fresh(1_999))
        assertEquals(state.data, state.fresh(62_000, maxAgeMs = 120_000L))
    }

    @Test fun onlyTrustRecentPositionsFromThisBoot() {
        val time = 1_000_000_000_000L
        assertTrue(recentFix(time, time))
        assertTrue(recentFix(time - 899_999_999_999L, time))
        assertFalse(recentFix(time - 900_000_000_000L, time))
        assertFalse(recentFix(time + 1L, time))
        assertFalse(recentFix(0L, 10L))
    }

    @Test fun serviceDayAndArrivalClocksBelongToMadrid() {
        val zone = TimeZone.getDefault()
        val locale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"))
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Taipei"))
            assertEquals("000006", Api.code(6))
            val time = Instant.parse("2026-12-30T22:59:00Z").toEpochMilli()
            assertEquals(LocalDate.of(2026, 12, 30), serviceTime(time).toLocalDate())
            assertEquals(LocalDate.of(2026, 12, 31), serviceTime(time + 60_000).toLocalDate())
            assertEquals("00:02", clockAt(time, 3))
            assertEquals("03:01", clockAt(Instant.parse("2026-03-29T00:59:00Z").toEpochMilli(), 2))
        } finally {
            TimeZone.setDefault(zone)
            Locale.setDefault(locale)
        }
    }

    @Test fun doNotShowMissingPredictionsAsArrivingNow() {
        val json = """{"data":{"tiempos":[
            {"codigoParada":"000321","codigoLinea":"000002"},
            {"codigoParada":"000321","codigoLinea":"000002","minutos":null},
            {"codigoParada":"000321","codigoLinea":"000002","minutos":"?"},
            {"codigoParada":"000321","codigoLinea":"000002","minutos":-1},
            {"codigoParada":"000321","codigoLinea":"000002","minutos":"5"}
        ]}}"""
        assertEquals(listOf(321 to Arrival(2, 0), 321 to Arrival(2, 5)), Api.parseArrivals(json))
    }

    @Test fun unparseableFixTimeIsNotReplacedWithNow() {
        val json = """{"data":{"vehiculos":[
            {"codigoLinea":"2","latitud":42.89,"longitud":-8.42,"fechaPosicion":"?"},
            {"codigoLinea":"2","latitud":42.89,"longitud":-8.42,"fechaPosicion":"2026-12-30T12:45:00"}
        ]}}"""
        assertEquals(Instant.parse("2026-12-30T11:45:00Z").toEpochMilli(), Api.parseVehicles(json).single().fixAt)
    }

    @Test fun rejectTimetablesForAnotherDateOrLine() {
        val day = LocalDate.of(2026, 12, 30)
        val json = """{"fecha":"2026-12-30","linea":"000006","trayectos":[
            {"idTrayecto":77,"servicios":[{"minutos":123},{"minutos":61},{"minutos":123}]}
        ]}"""
        assertEquals(mapOf(77 to listOf(61, 123)), Api.parseTimetable(json, 6, day))
        assertThrows(IllegalArgumentException::class.java) { Api.parseTimetable(json, 6, day.plusDays(1)) }
        assertThrows(IllegalArgumentException::class.java) { Api.parseTimetable(json, 7, day) }
    }
}
