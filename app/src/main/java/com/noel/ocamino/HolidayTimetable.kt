package com.noel.ocamino

import java.time.LocalDate
import java.time.LocalTime

internal const val HOLIDAY_NOTICE_URL =
    "https://bus.stela.gal/horarios-especiais-e-desvios-no-bus-urbano-en-fin-de-ano-e-ano-novo/"

// STELA's notice of 29 December 2026 links this table of last (p. 1) and first (p. 2) departures.
// https://bus.stela.gal/wp-content/uploads/2026/12/Stela-Bus-242531-Decembro-2026-e-1-Xaneiro-2027.pdf
private val dec31 = LocalDate.of(2026, 12, 31)
private val jan1 = LocalDate.of(2027, 1, 1)
private const val diversions = "Desvíos previstos por la San Silvestre de 17:00 a 19:00"

internal fun plannerNotice(day: LocalDate): String? = when (day) {
    dec31 -> "31 de diciembre · El servicio termina antes, salvo en la línea 12 (horario laborable). " +
        "$diversions en las líneas 1, 3–10 y C1–C6. La vuelta al recorrido habitual depende del fin de la carrera."
    jan1 -> "1 de enero · Horario especial. Confirma la salida antes de viajar."
    else -> null
}

private fun diversionNotice(line: Int): String {
    val detail = when (line) {
        7 -> "El recorrido empieza y termina en la rúa Curros Enríquez."
        21 -> "La C1 termina en la rúa da Rosa en vez de Xeneral Pardiñas y sale de allí hacia Camiño Francés."
        1, in 3..10, in 22..26 -> "Las paradas del desvío son a demanda."
        else -> return ""
    }
    return " · $diversions. $detail"
}

/** Route IDs are STELA's idTrayecto, independent of the order or language of the response. */
private class Last(val time: String, val origin: String = "", vararg val routes: Int) {
    val minute = LocalTime.parse(time).toSecondOfDay() / 60
    val label = if (origin.isEmpty()) time else "$origin $time"
}

// Only the lines whose two directions have different cutoffs need a list of route IDs.
// Line 12 keeps its normal weekday timetable.
private val lastDepartures = mapOf(
    1 to listOf(Last("21:00")),
    2 to listOf(Last("21:13", "Aeroporto", 20), Last("21:02", "Hórreo", 21)),
    3 to listOf(Last("21:00", "Vidán", 23, 27, 29), Last("20:45", "Costa Vella", 22, 26, 28)),
    4 to listOf(Last("20:30", "Valle Inclán", 6), Last("21:00", "Laraño", 7)),
    5 to listOf(Last("21:00", "Romaño y A Rocha")),
    6 to listOf(Last("21:00")),
    7 to listOf(Last("21:00")),
    8 to listOf(Last("20:45", "Susana", 45, 51, 74, 75), Last("21:00", "Grixoa", 44, 46, 47, 50)),
    9 to listOf(Last("20:00", "Valle Inclán", 18), Last("20:30", "Folgoso", 19)),
    10 to listOf(Last("21:00")),
    21 to listOf(Last("21:09")), // C1
    22 to listOf(Last("20:40")),
    23 to listOf(Last("21:00")),
    24 to listOf(Last("21:10")),
    25 to listOf(Last("20:30")),
    26 to listOf(Last("20:45")),
    31 to listOf(Last("20:15", "Barciela", 58), Last("19:30", "Tambre", 59)), // 1A
    35 to listOf(Last("19:50", "Sta. Cristina de Fecha", 60), Last("20:20", "Romaño", 61)), // 5A
    38 to listOf(Last("20:10", "Vixoi", 62), Last("20:25", "Sta. Lucía", 63)), // 8A
)

/** The day comes from the same Madrid clock as the timetable request. Live ETAs are separate. */
internal fun holidayTimetable(line: Int, day: LocalDate, times: Timetable): Timetable {
    // STELA returned an ordinary weekday on 1 January. The notice only confirms first departures.
    if (day == jan1 && (line in lastDepartures || line == 12)) return emptyMap()
    if (day != dec31) return times
    val limits = lastDepartures[line] ?: return times
    return times.mapValues { (route, departures) ->
        val last = limits.firstOrNull { it.routes.isEmpty() || route in it.routes }
        if (last == null) departures else departures.filter { it <= last.minute }
    }
}

private fun firstDepartures(line: Int): String? = when (line) {
    1, 5 -> "10:00 en ambos sentidos"
    2 -> "Aeroporto 09:51, Hórreo 10:02"
    3 -> "Reborido 09:40, Vidán y Amio 10:00"
    4 -> "Valle Inclán 09:00, Laraño 09:30"
    6 -> "Noval y Os Tilos 10:00"
    7 -> "Aríns 10:00, Valle Inclán 10:30"
    8 -> "Susana 10:15, Tanatorio 09:30"
    9 -> "Valle Inclán 10:00, Folgoso 10:30"
    10 -> "10:30 en ambos sentidos"
    21, 22, 23, 25 -> "10:00"
    24, 26 -> "10:30"
    else -> null
}

internal fun holidayNotice(line: Int, day: LocalDate): String? {
    if (day != dec31 && day != jan1) return null
    val night = when (line) {
        22 -> " · Madrugada del 1, cada hora de 01:30 a 05:30"
        24 -> " · Madrugada del 1, cada hora de 01:00 a 06:00"
        else -> ""
    }
    if (day == dec31) {
        val limits = lastDepartures[line] ?: return null
        val last = limits.joinToString(", ") { it.label }
        val detail = if (line == 5) "Miramontes 20:45 → Romaño 21:00 → A Rocha · desde A Rocha 21:00" else last
        return "31 de diciembre · Últimas salidas $detail$night${diversionNotice(line)}"
    }
    val first = firstDepartures(line)
    return when {
        first != null -> "1 de enero · Primeras salidas diurnas $first$night"
        line == 12 || line in lastDepartures -> "1 de enero · STELA no indica el horario de esta línea en su aviso."
        else -> null
    }
}
