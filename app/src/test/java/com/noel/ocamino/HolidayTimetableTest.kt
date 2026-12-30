package com.noel.ocamino

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class HolidayTimetableTest {
    private val eve = LocalDate.of(2026, 12, 31)
    private val newYear = eve.plusDays(1)

    // The eight variants returned by horarios?linea=000006&fecha=2026-12-31 on 30 December.
    private val halfHours = (435..1365 step 30).toList()
    private val hours = (420..1320 step 60).toList()
    private val line6 = mapOf(
        30 to halfHours,
        31 to halfHours - listOf(495, 555, 855),
        32 to hours,
        33 to hours,
        34 to (450..1350 step 60).toList() - 1110,
        35 to (450..1350 step 60).toList(),
        36 to listOf(495, 555, 855),
        66 to listOf(1110),
    )

    @Test fun removesOnlyTheFourteenExtraLineSixDepartures() {
        val kept = holidayTimetable(6, eve, line6)
        assertEquals(128, line6.values.sumOf { it.size })
        assertEquals(114, kept.values.sumOf { it.size })
        assertEquals(line6.keys, kept.keys)
        assertTrue(kept.values.flatten().all { it <= 21 * 60 })
        assertEquals(21 * 60, kept.getValue(32).last())
        assertEquals(21 * 60, kept.getValue(33).last())
        assertEquals(kept, holidayTimetable(6, eve, kept))
        assertTrue(holidayNotice(6, eve)!!.contains("21:00"))
    }

    @Test fun usesTheOriginAndKeepsDeparturesAtTheCutoff() {
        fun check(line: Int, route: Int, h: Int, m: Int) {
            val last = h * 60 + m
            val times = mapOf(route to listOf(last - 1, last, last + 1))
            assertEquals("line $line route $route", listOf(last - 1, last), holidayTimetable(line, eve, times)[route])
        }
        check(2, 20, 21, 13)
        check(2, 21, 21, 2)
        for (r in listOf(22, 26, 28)) check(3, r, 20, 45)
        for (r in listOf(23, 27, 29)) check(3, r, 21, 0)
        check(4, 6, 20, 30)
        check(4, 7, 21, 0)
        for (r in listOf(45, 51, 74, 75)) check(8, r, 20, 45)
        for (r in listOf(44, 46, 47, 50)) check(8, r, 21, 0)
        check(9, 18, 20, 0)
        check(9, 19, 20, 30)
        check(31, 58, 20, 15)
        check(31, 59, 19, 30)
        check(35, 60, 19, 50)
        check(35, 61, 20, 20)
        check(38, 62, 20, 10)
        check(38, 63, 20, 25)
        check(21, 8, 21, 9)
        check(22, 9, 20, 40)
        check(23, 13, 21, 0)
        check(24, 11, 21, 10)
        check(25, 14, 20, 30)
        check(26, 15, 20, 45)
    }

    @Test fun theNoticeDoesNotRepeatOrChangeOtherService() {
        for (day in listOf(eve.minusDays(1), newYear.plusDays(1), eve.plusYears(1), newYear.plusYears(1))) {
            assertSame(line6, holidayTimetable(6, day, line6))
            assertNull(holidayNotice(6, day))
            assertNull(plannerNotice(day))
        }
        assertTrue(plannerNotice(eve)!!.contains("31 de diciembre"))
        assertTrue(plannerNotice(newYear)!!.contains("1 de enero"))
        assertTrue(holidayNotice(5, eve)!!.contains("Miramontes 20:45 → Romaño 21:00"))
        val regular = mapOf(64 to listOf(1270))
        assertSame(regular, holidayTimetable(12, eve, regular))
        assertNull(holidayNotice(12, eve))
        val unknown = mapOf(1000 to listOf(1400))
        assertEquals(unknown, holidayTimetable(2, eve, unknown))
        assertSame(unknown, holidayTimetable(999, newYear, unknown))
        assertNull(holidayNotice(999, newYear))
    }

    @Test fun raceDiversionsOnlyApplyToTheAnnouncedLinesOnDecember31() {
        val planner = plannerNotice(eve)!!
        assertTrue(planner.contains("línea 12 (horario laborable)"))
        assertTrue(planner.contains("17:00 a 19:00 en las líneas 1, 3–10 y C1–C6"))
        assertTrue(planner.contains("fin de la carrera"))
        assertFalse(plannerNotice(newYear)!!.contains("San Silvestre"))
        for (line in listOf(1, 3, 4, 5, 6, 7, 8, 9, 10, 21, 22, 23, 24, 25, 26)) {
            assertTrue("line $line", holidayNotice(line, eve)!!.contains("San Silvestre de 17:00 a 19:00"))
            assertFalse("line $line", holidayNotice(line, newYear)!!.contains("San Silvestre"))
        }
        for (line in listOf(2, 31, 35, 38)) {
            assertFalse("line $line", holidayNotice(line, eve)!!.contains("San Silvestre"))
        }
        assertTrue(holidayNotice(5, eve)!!.contains("a demanda"))
        assertTrue(holidayNotice(7, eve)!!.contains("empieza y termina en la rúa Curros Enríquez"))
        val c1 = holidayNotice(21, eve)!!
        assertTrue(c1.contains("rúa da Rosa en vez de Xeneral Pardiñas"))
        assertTrue(c1.contains("sale de allí hacia Camiño Francés"))
    }

    @Test fun januaryFirstDoesNotOfferAWeekdayScheduleOrInventMissingTrips() {
        assertTrue(holidayTimetable(6, newYear, line6).isEmpty())
        assertTrue(holidayNotice(6, newYear)!!.contains("Noval y Os Tilos 10:00"))
        assertTrue(holidayNotice(3, newYear)!!.contains("Reborido 09:40"))
        assertTrue(holidayNotice(2, newYear)!!.contains("Aeroporto 09:51, Hórreo 10:02"))
        for (line in listOf(12, 31, 35, 38)) {
            assertTrue(holidayTimetable(line, newYear, mapOf(1 to listOf(480))).isEmpty())
            assertTrue(holidayNotice(line, newYear)!!.contains("no indica"))
        }
    }

    @Test fun overnightServiceIsAnnouncedSeparatelyFromDaytimeDepartures() {
        for (day in listOf(eve, newYear)) {
            assertTrue(holidayNotice(22, day)!!.contains("cada hora de 01:30 a 05:30"))
            assertTrue(holidayNotice(24, day)!!.contains("cada hora de 01:00 a 06:00"))
        }
        val c2 = mapOf(9 to listOf(1240, 1260), 10 to listOf(30, 90))
        assertEquals(listOf(30, 90), holidayTimetable(22, eve, c2)[10])
        assertTrue(holidayTimetable(22, newYear, c2).isEmpty())
    }
}
