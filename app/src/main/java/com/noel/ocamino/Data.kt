package com.noel.ocamino

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import org.osmdroid.util.GeoPoint
import java.io.File
import java.text.Normalizer
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class Stop(val id: Int, val name: String, val lat: Double, val lon: Double, val lines: List<Int>) {
    val key: String = norm(name)
}

/** One way a line can run ("trayecto"): its stops in order and its street shape, both from the feed. */
class Route(val id: Int, name: String, val stops: List<Int>, private val shape: String, private val stopOf: (Int) -> Stop?) {
    val name = name.replace("( ", "(").replace(" )", ")").replace(Regex("\\s+"), " ").trim()
    private val parts = this.name.split(" - ").map { p -> p.trim().replaceFirstChar { it.uppercase() } }
    val from get() = parts.first()
    val to get() = parts.last()

    // Line 8's short run is named backwards. Reverse only the label when both
    // ends are swapped and the stops exactly follow the end of a longer run.
    internal fun orderedLabel(variants: List<Route>): Route {
        val backwards = from != to && variants.any { other ->
            other.stops.size > stops.size && other.from == to &&
                (from == other.to || from.endsWith(" ${other.to}")) &&
                other.stops.takeLast(stops.size) == stops
        }
        return if (backwards) Route(id, parts.asReversed().joinToString(" - "), stops, shape, stopOf) else this
    }

    // A terminal can also be the first stop on the way back (or on a loop).
    fun canBoardAt(stop: Int) = stops.indexOf(stop) in 0 until stops.lastIndex
    val path: RoutePath by lazy {
        val pts = decodePolyline(shape)
        val at = stops.mapNotNull(stopOf).map { GeoPoint(it.lat, it.lon) }
        RoutePath(if (pts.size > 1) pts else at, at)
    }
}

/**
 * [dirs]: the line's routes split into its two ways (a circular has one). A line has up to 12
 * routes (the 5: some trips go on to Bargo, some via Vite de Arriba...).
 */
class Line(val id: Int, val code: String, name: String, val color: Int, val dirs: List<List<Route>>) {
    val circular = dirs.size == 1
    val from = dirs[0][0].from
    val to = dirs[0][0].to
    val title = if (circular) dirs[0][0].name else "$from ⇄ $to"
    val key = norm(name + " " + dirs.flatten().joinToString(" ") { it.name })
    val routes get() = dirs.flatten()

    fun towards(d: Int): String = if (circular) dirs[0][0].name else dirs[d][0].to

    /** Where its buses go from [stop]: every end they may run to ("Noval / Vilamaior / Bando"), as the feed gives no more. */
    fun headingFrom(stop: Int): String {
        if (circular) return title
        val d = directionAt(stop) ?: return title
        return "→ " + dirs[d].filter { it.canBoardAt(stop) }.distinctBy { it.stops.last() }
            .map { it.to }.distinctBy(::norm).joinToString(" / ")
    }

    /** The direction that leaves from this stop (not one that ends there). */
    fun directionAt(stop: Int): Int? {
        val out = dirs.indices.filter { d -> dirs[d].any { r -> r.canBoardAt(stop) } }
        return out.singleOrNull() ?: if (circular) 0 else null
    }
}

fun norm(s: String): String =
    Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()

private fun JSONArray.ints(): List<Int> = (0 until length()).map { getInt(it) }
private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

private fun parseColor(hex: String): Int =
    (hex.trim().removePrefix("#").toLongOrNull(16)?.let { (0xFF000000 or it).toInt() }) ?: 0xFF607D8B.toInt()

/** The whole static network: lines, routes and stops. */
class Network(val lines: List<Line>, val stops: Map<Int, Stop>, private val sourceDay: String? = null) {
    // STELA publishes the next dated snapshot after midnight. If yesterday's file was
    // downloaded early this morning, retry in an hour instead of keeping it for 24 h.
    internal fun cacheCurrent(modified: Long, now: Long): Boolean {
        val today = serviceTime(now).toLocalDate()
        if (modified > now || serviceTime(modified).toLocalDate() != today) return false
        return sourceDay == today.toString() || now - modified < 3_600_000L
    }

    private val lineById = lines.associateBy { it.id }
    val sortedLines: List<Line> = lines.sortedWith(
        compareBy<Line>({ it.code.takeWhile(Char::isDigit).toIntOrNull() ?: 999 }, { it.code })
    )
    private val order = sortedLines.withIndex().associate { (i, l) -> l.id to i }
    val stopList = stops.values.filter { it.lines.isNotEmpty() }.sortedBy { it.id }

    fun stop(id: Int) = stops[id]
    fun line(id: Int) = lineById[id]
    fun linesAt(stop: Stop): List<Line> = stop.lines.mapNotNull(::line).sortedBy { order[it.id] }

    fun searchStops(q: String, limit: Int = 40): List<Stop> {
        val t = q.trim()
        if (t.isEmpty()) return emptyList()
        if (t.all(Char::isDigit)) {
            val n = t.map { it.digitToInt() }.joinToString("").trimStart('0')
            if (n.isEmpty()) return emptyList()
            return stopList.filter { it.id.toString().startsWith(n) }.sortedBy { it.id }.take(minOf(limit, 12))
        }
        val toks = norm(t).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (toks.isEmpty()) return emptyList()
        return stopList.filter { s -> toks.all { s.key.contains(it) } }
            .sortedWith(compareBy({ if (it.key.startsWith(toks[0])) 0 else 1 }, { it.key }))
            .take(limit)
    }

    fun searchLines(q: String): List<Line> {
        val n = norm(q.trim())
        if (n.isEmpty()) return emptyList()
        return sortedLines.filter { norm(it.code) == n || (n.length >= 3 && it.key.contains(n)) }
    }

    /** Stops everyone knows, for when there is no position to go by. */
    fun known(): List<Stop> = listOf(409, 691, 278, 112).mapNotNull(::stop).filter { it.lines.isNotEmpty() }.ifEmpty { busiest(4) }

    /** Stops with the most lines, at most one per 150 m so they are different places. */
    fun busiest(n: Int): List<Stop> = stopList.sortedByDescending { it.lines.size }.fold(emptyList()) { out, s ->
        if (out.size < n && out.none { distanceM(it.lat, it.lon, s.lat, s.lon) < 150 }) out + s else out
    }

    /** Closest stops to a point, as (stop, metres). */
    fun nearest(lat: Double, lon: Double, max: Int = 4, radius: Int = 600): List<Pair<Stop, Int>> {
        val all = stopList.map { it to distanceM(lat, lon, it.lat, it.lon) }.sortedBy { it.second }
        val inRadius = all.filter { it.second <= radius }.take(max)
        return if (inRadius.size >= 2) inRadius else all.take(2)
    }

    companion object {
        private const val CACHE = "red.json"

        // Use the same Santiago area as the vehicle feed. Reject missing fixes and reversed axes.
        private fun inArea(lat: Double, lon: Double) = lat in 42.5..43.3 && lon in -9.0..-8.0

        // The path is built lazily. Catch truncated or overflowing coordinate pairs before a
        // network reaches the map. An empty shape already falls back to the ordered stops.
        private fun checkShape(shape: String) {
            var width = 0
            var components = 0
            for (c in shape) {
                require(c in '?'..'~' && width < 6) { "Invalid polyline component" }
                width++
                if (c < '_') {
                    components++
                    width = 0
                }
            }
            require(width == 0 && components % 2 == 0) { "Incomplete polyline" }
            require(decodePolyline(shape).all { inArea(it.latitude, it.longitude) }) { "Invalid route position" }
        }

        /** Reads the compact format of tools/make_network.py and [compact]. */
        fun parse(text: String): Network {
            val root = JSONObject(text)
            require(root.getInt("v") == 1)
            val sa = root.getJSONArray("stops")
            val stops = (0 until sa.length()).associate { i ->
                val s = sa.getJSONArray(i)
                val stop = Stop(s.getInt(0), s.getString(1).trim(), s.getDouble(2), s.getDouble(3), s.getJSONArray(4).ints().distinct())
                require(inArea(stop.lat, stop.lon)) { "Invalid stop position for ${stop.id}" }
                stop.id to stop
            }
            require(stops.isNotEmpty() && stops.size == sa.length()) { "Missing or duplicate stops" }
            val lines = root.getJSONArray("lines").objects().map { l ->
                val routes = l.getJSONArray("routes").objects().map { r ->
                    val ids = r.getJSONArray("stops").ints()
                    // Circulars visit the same stop twice. Keep each visit aligned with stopM.
                    require(ids.size >= 2 && ids.all(stops::containsKey)) { "Missing route stops" }
                    val shape = r.getString("shape")
                    checkShape(shape)
                    Route(r.getInt("id"), r.getString("name"), ids, shape, stops::get)
                }
                require(routes.isNotEmpty() && routes.distinctBy { it.id }.size == routes.size) { "Missing or duplicate routes" }
                val ordered = routes.map { it.orderedLabel(routes) }
                Line(l.getInt("id"), l.getString("code"), l.getString("name"), parseColor(l.getString("bg")), split(ordered))
            }
            val lineIds = lines.map { it.id }.toSet()
            require(lines.isNotEmpty() && lineIds.size == lines.size) { "Missing or duplicate lines" }
            require(stops.values.all { s -> s.lines.all(lineIds::contains) }) { "Unknown line at stop" }
            return Network(lines, stops, root.optString("fecha").takeIf { it.isNotBlank() })
        }

        private fun shared(a: Route, b: Route): Double {
            val x = a.stops.toSet()
            val y = b.stops.toSet()
            return x.intersect(y).size.toDouble() / minOf(x.size, y.size).coerceAtLeast(1)
        }

        /**
         * The feed lists a line's routes without saying which way each runs. Opposite ways use the
         * other side of the street, so they share few stops: the route least like the first one
         * starts the second direction and the rest join whichever they share more stops with.
         */
        private fun split(routes: List<Route>): List<List<Route>> {
            val a = routes[0]
            val b = routes.drop(1).minByOrNull { shared(a, it) } ?: return listOf(routes)
            val common = a.stops.filter { it in b.stops }
            // The 2 (airport) has 3 stops and uses the same poles both ways: same stops, reversed.
            val reversed = common.size > 1 && b.stops.filter { it in common } == common.reversed()
            if (shared(a, b) >= 0.5 && !reversed) return listOf(routes)
            val (second, first) = routes.partition { it === b || (it !== a && shared(it, b) > shared(it, a)) }
            return listOf(first, second)
        }

        /** The site's own snapshot (~770 kB) in the compact format (~140 kB). */
        fun compact(raw: String): String {
            val d = JSONObject(raw)
            require(d.getInt("version") == 1)
            val lines = JSONArray()
            for (l in d.getJSONArray("lineas").objects()) {
                val routes = JSONArray()
                for (t in l.getJSONArray("trayectos").objects()) {
                    val pts = t.getJSONArray("recorrido")
                    routes.put(
                        JSONObject().put("id", t.getInt("id")).put("name", t.getString("nombre"))
                            .put("stops", JSONArray(t.getJSONArray("paradas").objects().map { it.getString("codigo").toInt() }))
                            .put("shape", encodePolyline((0 until pts.length()).map { pts.getJSONArray(it) }.map { GeoPoint(it.getDouble(1), it.getDouble(0)) })),
                    )
                }
                if (routes.length() == 0) continue
                lines.put(
                    JSONObject().put("id", l.getString("codigo").toInt()).put("code", l.getString("codigoPublico"))
                        .put("name", l.getString("nombre")).put("bg", l.getString("colorFondo")).put("routes", routes),
                )
            }
            val stops = JSONArray()
            val p = d.getJSONObject("paradas")
            for (k in p.keys()) {
                val s = p.getJSONObject(k)
                val pos = s.getJSONArray("posicion")
                val ls = s.getJSONArray("lineas")
                stops.put(
                    JSONArray().put(k.toInt()).put(s.getString("nombre")).put(pos.getDouble(1)).put(pos.getDouble(0))
                        .put(JSONArray((0 until ls.length()).map { ls.getString(it).toInt() })),
                )
            }
            return JSONObject().put("v", 1).put("fecha", d.optString("fecha"))
                .put("lines", lines).put("stops", stops).toString()
        }

        private fun complete(net: Network) = net.stops.size >= 300 && net.lines.size >= 10

        internal fun readCache(file: File): Network? {
            if (!file.isFile) return null
            val net = runCatching { parse(file.readText()) }.getOrNull()
            if (net != null && complete(net)) return net
            // Fall back to the APK and allow today's refresh to repair the cache.
            file.setLastModified(0L)
            return null
        }

        /** Last complete download, else the one bundled in the APK. */
        fun load(ctx: Context): Network {
            readCache(File(ctx.filesDir, CACHE))?.let { return it }
            return parse(ctx.assets.open(CACHE).bufferedReader().use { it.readText() })
        }

        /** Keep today's complete snapshot or try the network, leaving the fallback intact. */
        fun refreshIfStale(ctx: Context, current: Network): Network? {
            val f = File(ctx.filesDir, CACHE)
            if (f.isFile && current.cacheCurrent(f.lastModified(), System.currentTimeMillis())) return null
            val text = compact(Api.networkJson())
            val net = parse(text)
            if (!complete(net)) return null
            val tmp = File.createTempFile(CACHE, ".tmp", ctx.filesDir)
            try {
                tmp.writeText(text)
                if (!tmp.renameTo(f)) return null
            } finally {
                tmp.delete()
            }
            Log.i("OCamino", "network refreshed: ${net.lines.size} lines, ${net.stops.size} stops")
            return net
        }
    }
}

/**
 * Where most people go, one tap away and first in the search: the site's own address search puts
 * the station behind "A Estación de Verdía". [words]: other names people type.
 */
class Known(val short: String, val place: Place, private val words: String) {
    fun matches(q: String): Boolean {
        val all = norm("${place.name} $words").split(Regex("[^a-z0-9]+"))
        return norm(q).trim().split(Regex("\\s+")).all { t -> all.any { it.startsWith(t) } }
    }

    companion object {
        // The planner needs the terminal stop (321), not the centre of the airfield.
        private val airport = Place("Aeropuerto", "Rosalía de Castro, Lavacolla", 42.89192, -8.42169)
        private val oldAirport = airport.copy(lat = 42.89633, lon = -8.41514)

        internal fun restore(place: Place) = if (place == oldAirport) airport else place

        val all = listOf(
            Known("Estación", Place("Estación de tren y bus", "Estación Intermodal", 42.87065, -8.54592), "intermodal renfe autobuses trenes"),
            Known("Casco histórico", Place("Casco histórico", "Catedral, Praza do Obradoiro", 42.88059, -8.54569), "casco vello zona vella centro"),
            Known("Praza de Galicia", Place("Praza de Galicia", "Ensanche", 42.87617, -8.54422), "plaza zona nueva centro"),
            Known("Hospital", Place("Hospital Clínico", "CHUS", 42.87047, -8.56566), "universitario urgencias"),
            Known("Campus Sur", Place("Campus Sur", "Campus Vida, USC", 42.87600, -8.55900), "universidad universidade facultad"),
            Known("Campus Norte", Place("Campus Norte", "Burgo das Nacións, USC", 42.89122, -8.54472), "universidad universidade facultad auditorio"),
            Known("As Cancelas", Place("Centro Comercial As Cancelas", "Rúa do Vinte e Cinco de Xullo", 42.88924, -8.52647), "tiendas cine"),
            Known("Aeropuerto", airport, "aeroporto avion"),
            Known("Cidade da Cultura", Place("Cidade da Cultura", "Monte Gaiás", 42.87107, -8.52574), "ciudad gaias"),
        )

        /** The search's answers with the known places that fit first. */
        fun first(q: String, found: List<Place>): List<Place> =
            (all.filter { norm(q).isNotBlank() && it.matches(q) }.map { it.place } + found).distinctBy { norm(it.name) }
    }
}

fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Int = metres(lat1, lon1, lat2, lon2).toInt()

fun metres(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = sin(dLat / 2) * sin(dLat / 2) +
        cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
    return 2 * 6371000.0 * atan2(sqrt(a), sqrt(1 - a))
}

fun decodePolyline(s: String): List<GeoPoint> {
    val pts = ArrayList<GeoPoint>()
    var i = 0
    val v = intArrayOf(0, 0)
    while (i < s.length) {
        for (w in 0..1) {
            var shift = 0
            var res = 0
            while (true) {
                val b = s[i++].code - 63
                res = res or ((b and 0x1f) shl shift)
                shift += 5
                if (b < 0x20) break
            }
            v[w] += if (res and 1 != 0) (res shr 1).inv() else res shr 1
        }
        pts += GeoPoint(v[0] / 1e5, v[1] / 1e5)
    }
    return pts
}

fun encodePolyline(pts: List<GeoPoint>): String = buildString {
    var la = 0
    var lo = 0
    for (p in pts) {
        val a = (p.latitude * 1e5).roundToInt()
        val o = (p.longitude * 1e5).roundToInt()
        for (d in intArrayOf(a - la, o - lo)) {
            var v = if (d < 0) (d shl 1).inv() else d shl 1
            while (v >= 0x20) {
                append(((0x20 or (v and 0x1f)) + 63).toChar())
                v = v shr 5
            }
            append((v + 63).toChar())
        }
        la = a
        lo = o
    }
}
