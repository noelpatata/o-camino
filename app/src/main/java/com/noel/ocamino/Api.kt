package com.noel.ocamino

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** STELA supplies the wait in minutes. Only archived readings can omit the prediction time. */
data class Arrival(val line: Int, val minutes: Int, val sourceAt: Long? = null)

private const val MAX_SOURCE_AGE_MS = 180_000L
private const val MAX_CLOCK_SKEW_MS = 60_000L

// The feed can lag by over two minutes. Apply the same bounds at receipt and while cached.
internal fun sourceIsFresh(sourceAt: Long, now: Long) =
    sourceAt in (now - MAX_SOURCE_AGE_MS)..(now + MAX_CLOCK_SKEW_MS)

/** A bus as its GPS reported it at [fixAt]. The feed gives no bus number; [sense] is 1 or 2 for the way it runs. */
data class Vehicle(
    val line: Int, val sense: Int, val lat: Double, val lon: Double,
    val heading: Int, val kmh: Int, val fixAt: Long,
)

/** Somewhere to go: an address, a building, a stop. */
data class Place(val name: String, val detail: String, val lat: Double, val lon: Double)

/** One stretch of a [Trip]: on foot ([line] null) or by bus from [fromStop] to [toName]. */
data class Leg(
    val line: Int?, val towards: String, val fromStop: Int?, val fromName: String, val toName: String,
    val leaves: String, val arrives: String, val minutes: Int, val meters: Int, val stops: Int,
    val routeId: Int? = null, val toStop: Int? = null, val departureDay: LocalDate? = null,
)

data class Trip(val leaves: String, val arrives: String, val minutes: Int, val legs: List<Leg>)

/** Trips found, and the time to ask from for later ones. */
class Plan(val trips: List<Trip>, val later: String?)

/** Departures from the first stop, minutes of the day, by route id. */
typealias Timetable = Map<Int, List<Int>>

/** The public feed that bus.stela.gal's own pages read. No account, no key. All calls block. */
object Api {
    private const val SITE = "https://bus.stela.gal"
    private const val LIVE = "$SITE/wp-content/plugins/abus-santiago-plugin/tiempo-real.php"
    val MADRID: ZoneId = ZoneId.of("Europe/Madrid")

    private fun fetch(url: String, body: String? = null, planner: Boolean = false): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 6000
        c.readTimeout = 10000
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) OCamino")
        c.setRequestProperty("Accept", "application/json")
        try {
            if (body != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            val status = c.responseCode
            if (status != 200) {
                val detail = if (planner && status == 422) {
                    c.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                } else null
                throw responseError(status, detail)
            }
            return c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    // The wire format always uses ASCII digits, regardless of the phone's locale.
    internal fun code(id: Int) = id.toString().padStart(6, '0')

    /** A missing key means unusable readings. An empty list means no predictions. */
    fun arrivals(stops: List<Int>): Map<Int, List<Arrival>> {
        val out = mutableMapOf<Int, List<Arrival>>()
        for (part in stops.chunked(50)) {
            val body = JSONObject().put("codigosParada", JSONArray(part.map(::code))).put("tipoLinea", "U")
            val raw = fetch("$LIVE?ruta=paradas", body.toString())
            out.putAll(parseStopArrivals(raw, part, System.currentTimeMillis()))
        }
        return out
    }

    private fun arrivalRows(text: String) = JSONObject(text).getJSONObject("data").getJSONArray("tiempos")
    private fun JSONObject.stopCode() = optString("codigoParada").toIntOrNull()

    internal fun parseStopArrivals(text: String, stops: List<Int>, now: Long): Map<Int, List<Arrival>> {
        val rows = arrivalRows(text)
        // A stop can have both good and rejected rows, or be absent from the feed altogether.
        val reported = (0 until rows.length()).mapNotNull { rows.getJSONObject(it).stopCode() }.toSet()
        val good = rows.arrivals(now, failIfAllRejected = false).groupBy({ it.first }, { it.second })
        return stops.filter { it !in reported || it in good }
            .associateWith { good[it].orEmpty().sortedBy(Arrival::minutes) }
    }

    fun parseArrivals(text: String) = parseArrivals(text, null)
    internal fun parseArrivals(text: String, now: Long?) = arrivalRows(text).arrivals(now)

    private fun JSONArray.arrivals(now: Long?, failIfAllRejected: Boolean = true): List<Pair<Int, Arrival>> {
        // fechaTiempos dates the prediction. The operator already supplies the wait in minutos.
        return readings("fechaTiempos", now, failIfAllRejected) { o, at ->
            val line = o.optString("codigoLinea").toIntOrNull() ?: return@readings null
            val stop = o.stopCode() ?: return@readings null
            // A missing prediction is not a bus arriving now. Negative readings
            // do occur in the live feed for a bus already at the stop.
            val minutes = o.optString("minutos").toIntOrNull() ?: return@readings null
            stop to Arrival(line, minutes.coerceAtLeast(0), at)
        }
    }

    fun vehicles(): List<Vehicle> = parseVehicles(fetch("$LIVE?ruta=vehiculos"), System.currentTimeMillis())

    fun parseVehicles(text: String) = parseVehicles(text, null)

    internal fun parseVehicles(text: String, now: Long?): List<Vehicle> {
        val a = JSONObject(text).getJSONObject("data").getJSONArray("vehiculos")
        return a.readings("fechaPosicion", now) { o, at ->
            if (at == null) return@readings null
            val line = o.optString("codigoLinea").toIntOrNull() ?: return@readings null
            val lat = o.optDouble("latitud")
            val lon = o.optDouble("longitud")
            if (lat !in 42.5..43.3 || lon !in -9.0..-8.0) return@readings null // no fix yet
            Vehicle(line, o.optString("codigoTrayecto").lastOrNull()?.digitToIntOrNull() ?: 0, lat, lon, o.optInt("rumbo"), o.optInt("velocidad"), at)
        }
    }

    /** Live calls pass the receipt time. Archived responses can still be parsed without an age limit. */
    private inline fun <T : Any> JSONArray.readings(
        field: String, now: Long?, failIfAllRejected: Boolean = true, decode: (JSONObject, Long?) -> T?,
    ): List<T> {
        var stale = false
        var invalid = false
        val rows = (0 until length()).mapNotNull { i ->
            val o = getJSONObject(i)
            val at = runCatching {
                val local = LocalDateTime.parse(o.getString(field))
                // Madrid repeats an hour in autumn. Use the occurrence closest to receipt.
                // A time skipped by the spring change has no valid offset.
                MADRID.rules.getValidOffsets(local).map { local.toInstant(it).toEpochMilli() }
                    .minByOrNull { if (now == null) 0L else kotlin.math.abs(it - now) }
            }.getOrNull()
            if (now != null) {
                if (at == null) {
                    invalid = true
                    return@mapNotNull null
                }
                if (!sourceIsFresh(at, now)) {
                    stale = true
                    return@mapNotNull null
                }
            }
            decode(o, at)
        }
        // An empty feed is legitimate. A replay of an old response must cause a retry.
        if (failIfAllRejected && rows.isEmpty()) {
            if (stale) throw IOException("Stale $field")
            if (invalid) throw JSONException("Invalid $field")
        }
        return rows
    }

    fun timetable(line: Int, day: LocalDate): Timetable {
        val raw = fetch("$SITE/wp-json/timebus/v1/horarios?linea=${code(line)}&fecha=$day")
        return parseTimetable(raw, line, day)
    }

    internal fun parseTimetable(raw: String, line: Int, day: LocalDate): Timetable {
        val root = JSONObject(raw)
        require(root.getString("fecha") == day.toString() && root.getString("linea").toInt() == line)
        val t = root.getJSONArray("trayectos")
        val times = (0 until t.length()).associate { i ->
            val o = t.getJSONObject(i)
            val s = o.getJSONArray("servicios")
            o.getInt("idTrayecto") to (0 until s.length()).map { s.getJSONObject(it).getInt("minutos") }.distinct().sorted()
        }
        return holidayTimetable(line, day, times)
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    fun places(text: String): List<Place> = parsePlaces(fetch("$SITE/wp-json/timebus/v1/direcciones?texto=${enc(text)}"))

    fun parsePlaces(text: String): List<Place> {
        val a = JSONArray(text)
        return (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            val p = o.getJSONArray("posicion")
            Place(o.getString("nombre"), o.optString("detalle"), p.getDouble(1), p.getDouble(0))
        }
    }

    internal class NoStopsNearOrigin : IOException("No stops near origin")

    // A 422 alone does not tell us which input STELA rejected. Never display the raw server message.
    internal fun responseError(status: Int, plannerBody: String?): IOException {
        if (status == 422 && plannerBody != null) {
            val code = runCatching { JSONObject(plannerBody).optString("code") }.getOrNull()
            if (code == "timebus_origen_sin_paradas") return NoStopsNearOrigin()
        }
        return IOException("HTTP $status")
    }

    /** How to get from one point to another, leaving now or from [at] ("HH:mm" today). */
    fun plan(
        fromLat: Double, fromLon: Double, to: Place, at: String? = null, day: LocalDate = LocalDate.now(MADRID),
    ): Plan {
        val q = "desde=${enc("c:$fromLat,$fromLon")}&hasta=${enc("c:${to.lat},${to.lon}")}" +
            if (at == null) "" else "&dia=$day&hora=${enc(at)}"
        return parsePlan(fetch("$SITE/wp-json/timebus/v1/planificar?$q", planner = true), day)
    }

    fun parsePlan(text: String, requestedDay: LocalDate? = null): Plan {
        val root = JSONObject(text)
        val query = root.optJSONObject("salida")
        val day = query?.optString("dia")?.takeIf { it.isNotBlank() }?.let(LocalDate::parse) ?: requestedDay
        if (requestedDay != null && day != requestedDay) throw IOException("Plan for a different day")
        val a = root.getJSONArray("itinerarios")
        val trips = (0 until a.length()).map { i ->
            val t = a.getJSONObject(i)
            val legs = t.getJSONArray("tramos")
            var departure = day
            var previous = query?.optString("hora").orEmpty()
            Trip(t.getString("salida"), t.getString("llegada"), t.getInt("minutos"), (0 until legs.length()).map { j ->
                val l = legs.getJSONObject(j)
                val from = l.getJSONObject("desde")
                val leaves = l.optString("salida")
                // The query is dated, but the legs are only HH:mm, including overnight transfers.
                if (crossesMidnight(previous, leaves)) departure = departure?.plusDays(1)
                previous = leaves
                Leg(
                    line = if (l.getString("modo") == "bus") l.getJSONObject("linea").getString("codigo").toInt() else null,
                    routeId = l.optString("trayecto").toIntOrNull(),
                    toStop = l.getJSONObject("hasta").optString("codigo").toIntOrNull(),
                    towards = l.optString("hacia"),
                    fromStop = from.optString("codigo").toIntOrNull(),
                    fromName = from.optString("nombre"),
                    toName = l.getJSONObject("hasta").optString("nombre"),
                    leaves = leaves, arrives = l.optString("llegada"), departureDay = departure,
                    minutes = l.optInt("minutos"), meters = l.optInt("metros"),
                    // The feed lists the stops in between; he counts the one he gets off at too.
                    stops = (l.optJSONArray("paradas")?.length() ?: 0) + 1,
                )
            })
        }
        return Plan(trips, root.optString("siguiente").takeIf { it.matches(Regex("\\d\\d:\\d\\d")) })
    }

    fun networkJson(): String = fetch("$SITE/wp-content/uploads/timebus-web/red/red.json")
}
