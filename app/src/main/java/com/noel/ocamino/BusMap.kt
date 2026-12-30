package com.noel.ocamino

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.TilesOverlay
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot

private const val ME = 0xFF1E88E5.toInt()
private const val STOP_RING = 0xFF455A64.toInt()

/** Never drawn further than this past the last GPS point: buses stop at lights. */
private const val MAX_GUESS_S = 15.0

fun onColorArgb(c: Int): Int {
    val l = 0.299 * (c shr 16 and 0xFF) + 0.587 * (c shr 8 and 0xFF) + 0.114 * (c and 0xFF)
    return if (l > 158) 0xFF111111.toInt() else 0xFFFFFFFF.toInt()
}

/** The circulars have pastel colours that vanish as a line on the map or the page: darker there. */
fun strokeColor(c: Int): Int {
    if (onColorArgb(c) == 0xFFFFFFFF.toInt()) return c
    fun d(s: Int) = ((c shr s and 0xFF) * 0.62).toInt() shl s
    return 0xFF000000.toInt() or d(16) or d(8) or d(0)
}

/** Visit markers in paint order. The top visible hit wins, otherwise use the nearest within 24 dp. */
internal class MapTap<T> {
    private var nearest = 24f
    var selected: T? = null
        private set

    fun consider(distanceDp: Float, radiusDp: Float, marker: T) {
        if (distanceDp <= radiusDp) nearest = 0f
        else if (distanceDp <= nearest) nearest = distanceDp
        else return
        selected = marker
    }
}

/** Stops as rings and buses as badges, over the route. */
private class BusOverlay(ctx: Context) : Overlay() {
    var onStop: (Int) -> Unit = {}
    var onBus: ((Bus) -> Unit)? = null
    var color = STOP_RING
    var resumed = false
    var stops: List<Stop> = emptyList()
    var stopsFromZoom = 0.0
    var highlight: Int? = null
    var me: GeoPoint? = null
    var focusBus: Int? = null

    /** The way on screen; buses going the other way are drawn small and faded. Null: all alike. */
    var dir: Int? = null

    /** Line numbers on the buses instead of the bus icon (city map). */
    var codes = false

    /**
     * A bus gliding along its route: from its GPS point it keeps its speed for a few seconds, never
     * past the next stop. A reading behind the drawing makes it wait, never jump back.
     */
    private class Track(var bus: Bus, var shown: Double) {
        var cap = 0.0
        var drawnAt = 0L
        var moving = false
        val point get() = bus.route?.path?.pointAt(shown) ?: bus.point
    }

    private val tracks = HashMap<Int, Track>()

    fun setBuses(list: List<Bus>) {
        val now = SystemClock.uptimeMillis()
        tracks.keys.retainAll(list.map { it.id }.toSet())
        for (b in list) {
            val t = tracks[b.id]
            if (t == null || t.bus.route !== b.route || abs(b.m - t.shown) > 250) {
                tracks[b.id] = Track(b, b.m).also { it.drawnAt = now }
            } else t.bus = b
            tracks.getValue(b.id).cap = maxOf(b.m, b.route?.path?.nextStopAfter(b.m) ?: 0.0)
        }
    }

    private fun place(t: Track): GeoPoint {
        val b = t.bus
        val path = b.route?.path ?: return b.point
        val now = SystemClock.uptimeMillis()
        val age = ((System.currentTimeMillis() - b.v.fixAt) / 1000.0).coerceIn(0.0, MAX_GUESS_S)
        val mps = if (b.v.kmh < 4) 0.0 else b.v.kmh / 3.6 * 0.7
        val target = minOf(b.m + mps * age, t.cap)
        val dt = ((now - t.drawnAt) / 1000.0).coerceIn(0.0, 1.0)
        t.drawnAt = now
        val gap = target - t.shown
        t.shown += when {
            gap > 250 -> gap
            gap > 0 -> minOf(gap, (mps * 2 + 8) * dt)
            gap > -60 -> 0.0
            else -> gap * minOf(1.0, dt / 1.5)
        }
        t.moving = (mps > 0 && age < MAX_GUESS_S && target < t.cap) ||
            target - t.shown > 0.01 || target - t.shown <= -60
        return path.pointAt(t.shown)
    }

    private val dp = ctx.resources.displayMetrics.density
    private val icon = ContextCompat.getDrawable(ctx, R.drawable.ic_bus)!!.mutate()
    private val p = Point()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    private fun Canvas.dot(x: Float, y: Float, r: Float, c: Int, edge: Int, w: Float) {
        fill.color = c
        drawCircle(x, y, r, fill)
        ring.color = edge
        ring.strokeWidth = w
        drawCircle(x, y, r, ring)
    }

    private inline fun visibleStops(map: MapView, visit: (Stop, GeoPoint, Float) -> Unit) {
        val zoom = map.zoomLevelDouble
        if (zoom < stopsFromZoom) return
        val box = map.boundingBox.increaseByScale(1.1f)
        for (s in stops) {
            val g = GeoPoint(s.lat, s.lon)
            if (box.contains(g)) visit(s, g, if (s.id == highlight) 7f else if (zoom < 14) 3f else 4.5f)
        }
    }

    // The other way first, underneath; the bus coming to him last, on top.
    private fun drawOrder() = tracks.values.sortedWith(compareBy({ dir == null || it.bus.dir == dir }, { it.bus.id == focusBus }, { it.bus.id }))

    private fun badgeRadius(b: Bus) = if (dir != null && b.dir != dir) 9f else if (codes) 12f else 14f

    override fun draw(c: Canvas, map: MapView, shadow: Boolean) {
        if (shadow) return
        val pj = map.projection
        visibleStops(map) { s, g, radius ->
            pj.toPixels(g, p)
            c.dot(p.x.toFloat(), p.y.toFloat(), radius * dp, if (s.id == highlight) color else -1, color, 2.5f * dp)
        }
        for (t in drawOrder()) {
            val b = t.bus
            pj.toPixels(place(t), p)
            val x = p.x.toFloat()
            val y = p.y.toFloat()
            val faded = dir != null && b.dir != dir
            val bg = if (faded) (b.line.color and 0x00FFFFFF) or 0x99000000.toInt() else b.line.color
            val r = badgeRadius(b) * dp
            if (b.id == focusBus) {
                ring.color = ME
                ring.strokeWidth = 3.5f * dp
                c.drawCircle(x, y, r + 4.5f * dp, ring)
            }
            if (!faded) {
                fill.color = 0x55000000
                c.drawCircle(x, y + 1.5f * dp, r + dp, fill)
            }
            c.dot(x, y, r, bg, if (faded) 0xB3FFFFFF.toInt() else -1, 2f * dp)
            val on = onColorArgb(b.line.color)
            if (codes) {
                text.textSize = (if (b.line.code.length > 1) 11f else 13f) * dp
                text.color = on
                c.drawText(b.line.code, x, y - (text.ascent() + text.descent()) / 2, text)
            } else {
                val ir = (r * 0.66f).toInt()
                icon.setTint(on)
                icon.setBounds(x.toInt() - ir, y.toInt() - ir, x.toInt() + ir, y.toInt() + ir)
                icon.draw(c)
            }
        }
        me?.let { g ->
            pj.toPixels(g, p)
            fill.color = 0x331E88E5
            c.drawCircle(p.x.toFloat(), p.y.toFloat(), 16f * dp, fill)
            c.dot(p.x.toFloat(), p.y.toFloat(), 7f * dp, ME, -1, 2.5f * dp)
        }
        // OpenStreetMap asks for its credit on the map.
        text.textSize = 10f * dp
        text.textAlign = Paint.Align.RIGHT
        text.color = 0xFF555555.toInt()
        val credit = "© OpenStreetMap"
        pj.save(c, false, false)
        fill.color = 0xCCFFFFFF.toInt()
        c.drawRect(map.width - text.measureText(credit) - 10 * dp, map.height - 16 * dp, map.width.toFloat(), map.height.toFloat(), fill)
        c.drawText(credit, map.width - 5 * dp, map.height - 4.5f * dp, text)
        pj.restore(c, false)
        text.textAlign = Paint.Align.CENTER
        // ~12 fps is plenty for a bus and easy on the battery.
        if (resumed && map.isShown && tracks.values.any { it.moving }) map.postInvalidateDelayed(80)
    }

    override fun onSingleTapConfirmed(e: MotionEvent, map: MapView): Boolean {
        val pj = map.projection
        fun distanceDp(g: GeoPoint): Float {
            pj.toPixels(g, p)
            return hypot(p.x - e.x, p.y - e.y) / dp
        }
        val tap = MapTap<() -> Unit>()
        visibleStops(map) { s, g, radius ->
            tap.consider(distanceDp(g), radius + 1.25f) { onStop(s.id) }
        }
        onBus?.let { open ->
            for (t in drawOrder()) {
                tap.consider(distanceDp(t.point), badgeRadius(t.bus) + 1f) { open(t.bus) }
            }
        }
        val action = tap.selected ?: return false
        action()
        return true
    }
}

private class MapParts(val map: MapView, val route: Polyline, val other: Polyline, val over: BusOverlay)

/** A stop selected on this route can be far from the phone, e.g. when planning the return trip. */
internal fun mapFocus(net: Network, route: Route?, highlight: Int?, me: GeoPoint?): GeoPoint? {
    // Keep the city view in Santiago when the rider is away from the network, as on Home.
    if (route == null) return me?.takeIf { p ->
        net.stopList.any { distanceM(p.latitude, p.longitude, it.lat, it.lon) <= 3000 }
    }
    if (highlight != null && highlight in route.stops) {
        net.stop(highlight)?.let { return GeoPoint(it.lat, it.lon) }
    }
    return me
}

/** OpenStreetMap with live buses. With [route]: that route, its stops, and [other] faded. Without: the city. */
@Composable
fun BusMap(
    net: Network,
    buses: List<Bus>,
    resumed: Boolean,
    openStop: (Int) -> Unit,
    modifier: Modifier = Modifier,
    line: Line? = null,
    dir: Int? = null,
    route: Route? = null,
    other: Route? = null,
    highlight: Int? = null,
    me: GeoPoint? = null,
    focusBus: Int? = null,
    openBus: ((Bus) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val dark = isSystemInDarkTheme()
    val parts = remember {
        Configuration.getInstance().apply {
            userAgentValue = ctx.packageName
            osmdroidBasePath = File(ctx.cacheDir, "osmdroid")
            osmdroidTileCache = File(ctx.cacheDir, "osmdroid/tiles")
        }
        val dp = ctx.resources.displayMetrics.density
        val map = MapView(ctx).apply {
            // Compose can temporarily remove the view from its window. Dispose it exactly once.
            setDestroyMode(false)
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            isTilesScaledToDpi = true
            minZoomLevel = 11.0
            maxZoomLevel = 19.0
            controller.setZoom(14.0)
            controller.setCenter(GeoPoint(42.8782, -8.5448))
        }
        fun stroke(w: Float) = Polyline(map).apply {
            outlinePaint.strokeWidth = w * dp
            outlinePaint.strokeCap = Paint.Cap.ROUND
            outlinePaint.strokeJoin = Paint.Join.ROUND
            infoWindow = null
        }
        val under = stroke(3.5f)
        val top = stroke(6f)
        val over = BusOverlay(ctx)
        map.overlays.addAll(listOf(under, top, over))
        MapParts(map, top, under, over)
    }
    val map = parts.map
    val over = parts.over
    DisposableEffect(map) { onDispose { map.onDetach() } }
    DisposableEffect(map, resumed) {
        over.resumed = resumed
        if (resumed) {
            map.onResume()
            map.invalidate()
        }
        onDispose {
            over.resumed = false
            if (resumed) map.onPause()
        }
    }

    // A refreshed network can change stops and street geometry without changing any IDs.
    LaunchedEffect(map, net, line, route, other) {
        if (line == null || route == null) {
            over.codes = true
            over.color = STOP_RING
            over.stops = net.stopList
            over.stopsFromZoom = 15.5
            parts.route.setPoints(emptyList())
            parts.other.setPoints(emptyList())
        } else {
            val c = strokeColor(line.color)
            over.codes = false
            over.color = c
            over.stopsFromZoom = 0.0
            over.stops = route.stops.distinct().mapNotNull(net::stop)
            parts.route.setPoints(route.path.points)
            parts.route.outlinePaint.color = c
            parts.other.setPoints(other?.path?.points.orEmpty())
            parts.other.outlinePaint.color = (c and 0x00FFFFFF) or 0x59000000
        }
        map.invalidate()
    }
    // Key on availability so a moving nearest stop or GPS returning to a selected stop
    // doesn't undo the rider's pan and zoom.
    val focus = remember(net, route, highlight, me) { mapFocus(net, route, highlight, me) }
    DisposableEffect(map, route, focus != null) {
        var pending: MapView.OnFirstLayoutListener? = null
        if (route == null) {
            focus?.let { map.controller.setCenter(it) }
        } else if (route.path.points.size > 1) {
            val around = route.path.points.filter { p -> focus != null && distanceM(focus.latitude, focus.longitude, p.latitude, p.longitude) < 1800 }
            val box = BoundingBox.fromGeoPoints(if (around.size > 5) around else route.path.points).increaseByScale(1.15f)
            val fit = { map.zoomToBoundingBox(box, false, (24 * ctx.resources.displayMetrics.density).toInt()) }
            if (map.width > 0 && map.height > 0) fit() else {
                pending = MapView.OnFirstLayoutListener { _, _, _, _, _ -> fit() }
                map.addOnFirstLayoutListener(pending)
            }
        }
        onDispose { pending?.let(map::removeOnFirstLayoutListener) }
    }
    LaunchedEffect(map, net, buses) {
        // The previous snapshot's vehicles may remain until the first fresh reading comes in.
        over.setBuses(buses.filter { net.line(it.line.id) === it.line })
        map.invalidate()
    }

    AndroidView(
        factory = { map },
        // MapView paints tiles past its own edges.
        modifier = modifier.clipToBounds(),
        update = { m ->
            m.overlayManager.tilesOverlay.setColorFilter(if (dark) TilesOverlay.INVERT_COLORS else null)
            over.onStop = openStop
            over.onBus = openBus
            over.dir = dir
            over.highlight = highlight
            over.me = me
            over.focusBus = focusBus
            m.invalidate()
        },
    )
}
