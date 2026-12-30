package com.noel.ocamino

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.osmdroid.util.GeoPoint
import java.time.LocalDate

/** Favourite stops, in the order they were added. */
class Favourites(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("ocamino", Context.MODE_PRIVATE)
    val ids = mutableStateListOf<Int>().apply {
        addAll(prefs.getString("favs", "").orEmpty().split(',').mapNotNull { it.trim().toIntOrNull() }.distinct())
    }

    fun has(id: Int) = id in ids

    fun toggle(id: Int) {
        if (!ids.remove(id)) ids.add(id)
        prefs.edit().putString("favs", ids.joinToString(",")).apply()
    }
}

/** A trip kept on the home screen. [from] null: from wherever the phone is. */
data class SavedRoute(val from: Place?, val to: Place) {
    /** Turned round when the phone is nearer the far end: the same card works for the way back. */
    fun facing(lat: Double?, lon: Double?): SavedRoute {
        if (from == null || lat == null || lon == null) return this
        return if (metres(lat, lon, to.lat, to.lon) < metres(lat, lon, from.lat, from.lon)) SavedRoute(to, from) else this
    }
}

/** His own routes, in the order he added them. */
class SavedRoutes(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("ocamino", Context.MODE_PRIVATE)
    val list = mutableStateListOf<SavedRoute>().apply {
        runCatching { addAll(parse(prefs.getString("routes", "[]")!!)) }
    }

    /** Saved either way round. */
    fun find(r: SavedRoute) = list.firstOrNull { it == r || (it.from == r.to && it.to == r.from) }

    fun toggle(r: SavedRoute) {
        val old = find(r)
        if (old != null) list.remove(old) else list.add(r)
        prefs.edit().putString("routes", write(list)).apply()
    }

    companion object {
        private fun json(p: Place) = JSONObject().put("n", p.name).put("d", p.detail).put("la", p.lat).put("lo", p.lon)
        private fun place(o: JSONObject) = Known.restore(
            Place(o.getString("n"), o.getString("d"), o.getDouble("la"), o.getDouble("lo")),
        )

        fun write(l: List<SavedRoute>): String = JSONArray().also { a ->
            l.forEach { r -> a.put(JSONObject().put("to", json(r.to)).also { o -> r.from?.let { o.put("from", json(it)) } }) }
        }.toString()

        fun parse(text: String): List<SavedRoute> = JSONArray(text).let { a ->
            (0 until a.length()).map { i -> a.getJSONObject(i).let { o -> SavedRoute(o.optJSONObject("from")?.let(::place), place(o.getJSONObject("to"))) } }.distinct()
        }
    }
}

data class Live<T>(val data: T? = null, val at: Long = 0L, val failed: Boolean = false) {
    // A stale reading must not count down to "arriving now" after a failed
    // poll or a long time in the background.
    fun fresh(now: Long = System.currentTimeMillis(), maxAgeMs: Long = 60_000L): T? =
        if (!failed && now - at in 0L until maxAgeMs) data else null
}

/**
 * A bus placed on its line: [m] metres along [route] of direction [dir], or [route] null when it is
 * off every route (depot, detour) and only its GPS point counts. [id] is ours, see [LiveStore.follow].
 */
class Bus(
    val id: Int, val line: Line, val dir: Int, val route: Route?, val m: Double, val v: Vehicle,
    private val sharedPath: Boolean = false,
) {
    val point get() = GeoPoint(v.lat, v.lon)

    // The marker can snap to a shared segment without implying a particular destination.
    fun selection() = BusSelection(dir, route?.id?.takeUnless { sharedPath })
}

/** Keep a genuinely empty response distinct from one where every reading has expired. */
private inline fun <T> Live<List<T>>.freshRows(now: Long, sourceAt: (T) -> Long): List<T>? {
    val rows = fresh(now) ?: return null
    if (rows.all { sourceIsFresh(sourceAt(it), now) }) return rows
    return rows.filter { sourceIsFresh(sourceAt(it), now) }.takeIf { it.isNotEmpty() }
}

internal fun Live<List<Arrival>>.freshArrivals(now: Long = System.currentTimeMillis()) =
    freshRows(now) { it.sourceAt ?: at }

internal fun Live<List<Bus>>.freshBuses(now: Long = System.currentTimeMillis()) =
    freshRows(now) { it.v.fixAt }

/** Resolve “where I am” before looking up a saved trip, including its live boarding stop. */
internal data class PlanRequest(val origin: Pair<Double, Double>, val to: Place)

internal fun SavedRoute.request(lat: Double?, lon: Double?): PlanRequest? {
    val start = from?.let { it.lat to it.lon } ?: if (lat != null && lon != null) lat to lon else return null
    return PlanRequest(start, to)
}

/** Live data shared by every screen, so going from a list to a stop shows numbers at once. */
class LiveStore {
    val stops = mutableStateMapOf<Int, Live<List<Arrival>>>()
    internal val plans = mutableStateMapOf<PlanRequest, Live<Plan>>()
    internal var planDay by mutableStateOf(LocalDate.now(Api.MADRID))
        private set
    private val noStops = mutableStateMapOf<Pair<Double, Double>, LocalDate>()
    var buses by mutableStateOf(Live<List<Bus>>())
        private set
    private val timetables = mutableMapOf<Int, Pair<LocalDate, Live<Timetable>>>()
    private var nextId = 1

    /** Invalidate only changed rows. A stale feed must not turn into a successful empty result. */
    internal fun expireReadings(now: Long) {
        val day = serviceTime(now).toLocalDate()
        if (day != planDay) {
            plans.clear()
            noStops.clear()
            planDay = day
        }
        for ((id, reading) in stops.toMap()) {
            if (reading.failed || reading.data == null) continue
            val valid = reading.freshArrivals(now)
            if (valid !== reading.data) stops[id] = reading.copy(data = valid, failed = valid == null)
        }
        if (!buses.failed && buses.data != null) {
            val valid = buses.freshBuses(now)
            if (valid !== buses.data) buses = buses.copy(data = valid, failed = valid == null)
        }
    }

    private suspend fun <T> fetch(what: String, block: () -> T): Result<T> = try {
        Result.success(withContext(Dispatchers.IO) { block() })
    } catch (e: CancellationException) {
        throw e // screen left: not a failure
    } catch (e: Exception) {
        Log.w("OCamino", "$what: $e")
        Result.failure(e)
    }

    /** Runs [step] every [ms] while the caller is active, slowing down to a minute while it fails. */
    private suspend fun poll(ms: Long, step: suspend () -> Boolean) {
        var wait = ms
        while (true) {
            wait = if (step()) ms else minOf(wait * 2, 60_000L)
            delay(wait)
        }
    }

    suspend fun followStops(ids: List<Int>, everyMs: Long) {
        if (ids.isEmpty()) return
        val requested = ids.distinct()
        poll(everyMs) {
            val readings = fetch("stops") { Api.arrivals(requested) }.getOrNull()
            val now = System.currentTimeMillis()
            for (id in requested) {
                val list = readings?.get(id)
                stops[id] = if (list != null) Live(list, now) else (stops[id] ?: Live()).copy(failed = true)
            }
            !readings.isNullOrEmpty()
        }
    }

    /** Every bus in the city, every 5 s like the site's own map. */
    suspend fun followBuses(net: Network) = poll(5_000) {
        val r = fetch("vehicles") { Api.vehicles() }
        r.onSuccess { list ->
            val old = buses.freshBuses().orEmpty()
            buses = Live(withContext(Dispatchers.Default) { follow(net, list, old) }, System.currentTimeMillis())
        }.onFailure { buses = buses.copy(failed = true) }
        r.isSuccess
    }

    /**
     * The feed does not say which bus is which, so each keeps the id of the nearest bus of its line
     * in the previous reading, if it could have driven from there.
     */
    internal fun follow(net: Network, list: List<Vehicle>, old: List<Bus>): List<Bus> {
        val pairs = list.flatMapIndexed { i, v ->
            old.filter { it.line.id == v.line }.mapNotNull { o ->
                val d = metres(v.lat, v.lon, o.v.lat, o.v.lon)
                val dt = (v.fixAt - o.v.fixAt) / 1000.0
                if (dt >= 0 && d <= 100 + dt * 25) Triple(i, o.id, d + if (v.sense == o.v.sense) 0 else 150) else null
            }
        }.sortedBy { it.third }
        val ids = HashMap<Int, Int>()
        val used = HashSet<Int>()
        for ((i, id, _) in pairs) if (i !in ids && used.add(id)) ids[i] = id
        return list.mapIndexedNotNull { i, v -> net.line(v.line)?.let { place(ids[i] ?: nextId++, it, v) } }
    }

    /**
     * Which way it runs and where on the route. A moving bus is trusted by its GPS and heading:
     * the feed's sense digit is usually right but sometimes stale at the end of a trip. Standing
     * still it has no heading, so there the digit decides.
     */
    private fun place(id: Int, line: Line, v: Vehicle): Bus {
        val g = GeoPoint(v.lat, v.lon)
        val heading = v.heading.takeIf { v.kmh > 5 }
        val matches = line.dirs.map { routes ->
            routes.mapNotNull { r -> r.path.snap(g, heading)?.let { r to it } }
        }
        val best = matches.map { routes -> routes.minByOrNull { it.second.off } }
        val told = (v.sense - 1).takeIf { it in line.dirs.indices }
        val off = best.map { it?.second?.off ?: Double.MAX_VALUE }
        val near = off.indices.minByOrNull { off[it] } ?: 0
        val dir = when {
            told == null -> near
            heading != null && off[near] < 40 && off[told] > 60 -> near
            else -> told
        }
        val b = best[dir]?.takeIf { it.second.off < 60 }
        val shared = b != null && matches[dir].any { (route, snap) ->
            route.stops.last() != b.first.stops.last() && snap.off <= b.second.off + 10
        }
        return Bus(id, line, dir, b?.first, b?.second?.m ?: 0.0, v, shared)
    }

    suspend fun places(text: String): Result<List<Place>> = fetch("places") { Api.places(text) }

    suspend fun plan(
        lat: Double, lon: Double, to: Place, at: String?, day: LocalDate = LocalDate.now(Api.MADRID),
    ): Result<Plan> = planFrom(lat to lon, day) { fetch("plan") { Api.plan(lat, lon, to, at, day) } }

    /** A GPS fix can disappear on pause. Keep STELA's answer across screens for this Madrid day. */
    internal suspend fun planFrom(
        origin: Pair<Double, Double>, day: LocalDate, search: suspend () -> Result<Plan>,
    ): Result<Plan> {
        if (noStops[origin] == day) return Result.failure(Api.NoStopsNearOrigin())
        val result = search()
        if (result.exceptionOrNull() is Api.NoStopsNearOrigin) {
            noStops.entries.removeAll { it.value != day }
            noStops[origin] = day
            plans.keys.removeAll { it.origin == origin }
        }
        return result
    }

    internal fun needsOrigin(request: PlanRequest) = noStops[request.origin] == LocalDate.now(Api.MADRID)

    /** Multiple destinations can share a GPS origin that STELA has already rejected today. */
    internal suspend fun followPlans(requests: List<PlanRequest>) {
        plans.keys.retainAll(requests.toSet())
        if (requests.isEmpty()) return
        val day = planDay
        poll(60_000) {
            for (r in requests) {
                if (noStops[r.origin] == day) continue
                val p = plan(r.origin.first, r.origin.second, r.to, null, day)
                val received = System.currentTimeMillis()
                if (serviceTime(received).toLocalDate() != day) return@poll true
                if (p.exceptionOrNull() !is Api.NoStopsNearOrigin) {
                    plans[r] = Live(p.getOrNull(), received, p.isFailure)
                }
            }
            true
        }
    }

    /** Keep at most one service date per line and pick up same-day changes. */
    suspend fun timetable(line: Int, day: LocalDate): Timetable? {
        timetables[line]?.takeIf { it.first == day }?.second
            ?.fresh(maxAgeMs = 15 * 60_000L)?.let { return it }
        return fetch("timetable $line") { Api.timetable(line, day) }.getOrNull()
            ?.also { timetables[line] = day to Live(it, System.currentTimeMillis()) }
    }
}

object Locator {
    fun precise(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun granted(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED || precise(ctx)

    /** Emit the newest usable cached fix, then at most one fresh fix. Called on the main thread. */
    @SuppressLint("MissingPermission")
    fun locate(ctx: Context, request: CancellationSignal, onFix: (Location) -> Unit) {
        if (request.isCanceled || !granted(ctx)) return
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return
        val providers = runCatching { lm.getProviders(true) }.getOrDefault(emptyList())
        val fused = if (Build.VERSION.SDK_INT >= 31) LocationManager.FUSED_PROVIDER else null
        val sources = locationSources(providers, fused, precise(ctx))
        val primary = sources.firstOrNull() ?: return
        val cached = sources.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull()?.usableFix() }
            .maxByOrNull { it.elapsedRealtimeNanos }
        cached?.let(onFix)
        if (request.isCanceled) return

        val handler = Handler(ctx.mainLooper)
        val first = CancellationSignal()
        val second = CancellationSignal()
        fun stop() {
            handler.removeCallbacksAndMessages(null)
            first.cancel()
            second.cancel()
        }
        fun receive(raw: Location?) {
            if (request.isCanceled || first.isCanceled || !granted(ctx)) return
            if (raw?.provider == LocationManager.GPS_PROVIDER && !precise(ctx)) return
            val fix = raw?.usableFix() ?: return
            if (fix.elapsedRealtimeNanos < (cached?.elapsedRealtimeNanos ?: 0L)) return
            stop()
            onFix(fix)
        }
        fun ask(provider: String, signal: CancellationSignal) {
            if (request.isCanceled || !granted(ctx)) return
            if (provider == LocationManager.GPS_PROVIDER && !precise(ctx)) return
            runCatching {
                if (Build.VERSION.SDK_INT == 30) {
                    // getCurrentLocation can repeatedly return the same future-dated cache on API 30.
                    val listener = LocationListener { receive(it) }
                    lm.requestLocationUpdates(provider, 0L, 0f, ctx.mainExecutor, listener)
                    signal.setOnCancelListener { runCatching { lm.removeUpdates(listener) } }
                } else {
                    lm.getCurrentLocation(provider, signal, ctx.mainExecutor, ::receive)
                }
            }
        }
        // An enabled network provider may stay silent. Keep it available indoors while GPS tries.
        request.setOnCancelListener(::stop)
        if (sources.size > 1) handler.postDelayed({ ask(sources[1], second) }, 3_000L)
        ask(primary, first)
    }
}

internal fun locationSources(enabled: List<String>, fused: String?, fine: Boolean): List<String> = buildList {
    when {
        fused != null && fused in enabled -> add(fused)
        LocationManager.NETWORK_PROVIDER in enabled -> add(LocationManager.NETWORK_PROVIDER)
    }
    if (fine && LocationManager.GPS_PROVIDER in enabled) add(LocationManager.GPS_PROVIDER)
}

internal const val FIX_LIFETIME_NS = 15 * 60 * 1_000_000_000L

internal fun recentFix(fixNanos: Long, nowNanos: Long) =
    fixNanos > 0 && nowNanos - fixNanos in 0L until FIX_LIFETIME_NS

// Some Android 11 GPS fixes contain Unix time in both clocks. Only convert matching
// timestamps and preserve the original age, including the 15-minute expiry.
internal fun fixTimeNanos(elapsed: Long, utcMs: Long, uptime: Long, nowMs: Long, api30Gps: Boolean): Long? {
    if (recentFix(elapsed, uptime)) return elapsed
    if (!api30Gps || elapsed <= uptime || utcMs <= 0 || utcMs > nowMs) return null
    val stampMs = elapsed / 1_000_000L
    if (utcMs !in (stampMs - 1_000L)..(stampMs + 1_000L)) return null
    val ageMs = nowMs - utcMs
    if (ageMs > uptime / 1_000_000L) return null
    return (uptime - ageMs * 1_000_000L).takeIf { recentFix(it, uptime) }
}

private fun Location.usableFix(): Location? {
    if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
    val t = fixTimeNanos(
        elapsedRealtimeNanos, time, SystemClock.elapsedRealtimeNanos(), System.currentTimeMillis(),
        api30Gps = Build.VERSION.SDK_INT == 30 && provider == LocationManager.GPS_PROVIDER,
    ) ?: return null
    return if (t == elapsedRealtimeNanos) this else Location(this).apply { elapsedRealtimeNanos = t }
}
