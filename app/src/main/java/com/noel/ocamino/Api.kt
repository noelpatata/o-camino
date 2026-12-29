package com.noel.ocamino

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** The next bus of a line at a stop. The feed gives one per line. */
data class Arrival(val line: Int, val minutes: Int)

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

    private fun fetch(url: String, body: String? = null): String {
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
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    /** Next buses at each of [stops]; at most 50 stops per request, like the site does. */
    fun arrivals(stops: List<Int>): Map<Int, List<Arrival>> {
        val out = stops.associateWith { ArrayList<Arrival>() }
        for (part in stops.chunked(50)) {
            val body = JSONObject().put("codigosParada", JSONArray(part.map { "%06d".format(it) })).put("tipoLinea", "U")
            for ((stop, a) in parseArrivals(fetch("$LIVE?ruta=paradas", body.toString()))) out[stop]?.add(a)
        }
        return out.mapValues { (_, l) -> l.sortedBy { it.minutes } }
    }

    fun parseArrivals(text: String): List<Pair<Int, Arrival>> {
        val t = JSONObject(text).getJSONObject("data").getJSONArray("tiempos")
        return (0 until t.length()).mapNotNull { i ->
            val o = t.getJSONObject(i)
            val line = o.optString("codigoLinea").toIntOrNull() ?: return@mapNotNull null
            val stop = o.optString("codigoParada").toIntOrNull() ?: return@mapNotNull null
            stop to Arrival(line, o.optInt("minutos").coerceAtLeast(0))
        }
    }

    fun vehicles(): List<Vehicle> = parseVehicles(fetch("$LIVE?ruta=vehiculos"))

    fun parseVehicles(text: String): List<Vehicle> {
        val a = JSONObject(text).getJSONObject("data").getJSONArray("vehiculos")
        return (0 until a.length()).mapNotNull { i ->
            val o = a.getJSONObject(i)
            val line = o.optString("codigoLinea").toIntOrNull() ?: return@mapNotNull null
            val lat = o.optDouble("latitud")
            val lon = o.optDouble("longitud")
            if (lat !in 42.5..43.3 || lon !in -9.0..-8.0) return@mapNotNull null // no fix yet
            val at = runCatching {
                LocalDateTime.parse(o.getString("fechaPosicion")).atZone(MADRID).toInstant().toEpochMilli()
            }.getOrDefault(System.currentTimeMillis())
            Vehicle(line, o.optString("codigoTrayecto").lastOrNull()?.digitToIntOrNull() ?: 0, lat, lon, o.optInt("rumbo"), o.optInt("velocidad"), at)
        }
    }

    fun timetable(line: Int, day: LocalDate): Timetable {
        val t = JSONObject(fetch("$SITE/wp-json/timebus/v1/horarios?linea=${"%06d".format(line)}&fecha=$day")).getJSONArray("trayectos")
        return (0 until t.length()).associate { i ->
            val o = t.getJSONObject(i)
            val s = o.getJSONArray("servicios")
            o.getInt("idTrayecto") to (0 until s.length()).map { s.getJSONObject(it).getInt("minutos") }.distinct().sorted()
        }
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

    /** How to get from one point to another, leaving now or from [at] ("HH:mm" today). */
    fun plan(fromLat: Double, fromLon: Double, to: Place, at: String? = null): Plan {
        val q = "desde=${enc("c:$fromLat,$fromLon")}&hasta=${enc("c:${to.lat},${to.lon}")}" +
            if (at == null) "" else "&dia=${LocalDate.now(MADRID)}&hora=${enc(at)}"
        return parsePlan(fetch("$SITE/wp-json/timebus/v1/planificar?$q"))
    }

    fun parsePlan(text: String): Plan {
        val root = JSONObject(text)
        val a = root.optJSONArray("itinerarios") ?: JSONArray()
        val trips = (0 until a.length()).map { i ->
            val t = a.getJSONObject(i)
            val legs = t.getJSONArray("tramos")
            Trip(t.getString("salida"), t.getString("llegada"), t.getInt("minutos"), (0 until legs.length()).map { j ->
                val l = legs.getJSONObject(j)
                val from = l.getJSONObject("desde")
                Leg(
                    line = l.optJSONObject("linea")?.optString("codigo")?.toIntOrNull().takeIf { l.optString("modo") == "bus" },
                    towards = l.optString("hacia"),
                    fromStop = from.optString("codigo").toIntOrNull(),
                    fromName = from.optString("nombre"),
                    toName = l.getJSONObject("hasta").optString("nombre"),
                    leaves = l.optString("salida"), arrives = l.optString("llegada"),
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
