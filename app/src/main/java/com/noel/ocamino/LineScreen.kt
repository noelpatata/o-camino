@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.noel.ocamino

import android.location.Location
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.osmdroid.util.GeoPoint
import java.time.LocalTime
import kotlin.math.ceil

/** Minutes shown for a reading taken [at], counted down since; holds until a full minute has gone. */
private fun left(minutes: Int, at: Long, now: Long): Int =
    ceil((minutes * 60 - (now - at) / 1000) / 60.0).toInt().coerceIn(0, minutes)

private fun hhmm(m: Int) = "%02d:%02d".format(m / 60 % 24, m % 60)

/** On foot to a stop [m] metres away as the crow flies: streets add ~30 %, 80 m a minute. */
fun walkMinutes(m: Int?): Int = if (m == null || m <= 40) 0 else ceil(m * 1.3 / 80.0).toInt()

/** The stop he would board at; [meters] away by GPS, or null for the stop he opened the line from. */
private class MyStop(val stop: Int, val meters: Int?)

/** Further than this from every stop of the line, he is not "at" it. */
private const val NEAR_M = 1500

/** The stop he opened the line from (a planned trip boards there), else the nearest one. */
private fun myStopOn(net: Network, route: Route, fix: Location?, fromStop: Int?): MyStop? {
    fun at(s: Stop) = MyStop(s.id, fix?.let { distanceM(it.latitude, it.longitude, s.lat, s.lon) })
    fromStop?.takeIf { it in route.stops }?.let(net::stop)?.let { s ->
        return at(s).takeIf { (it.meters ?: 0) <= NEAR_M } ?: MyStop(s.id, null)
    }
    if (fix == null) return null
    return route.stops.mapNotNull(net::stop).map(::at).minByOrNull { it.meters ?: 0 }?.takeIf { (it.meters ?: 0) <= NEAR_M }
}

@Composable
fun rememberFix(resumed: Boolean): Location? {
    val ctx = LocalContext.current
    val granted = Locator.granted(ctx)
    var fix by remember(ctx, resumed, granted) { mutableStateOf<Location?>(null) }
    LaunchedEffect(ctx, resumed, granted) {
        if (!resumed || !granted) return@LaunchedEffect
        while (Locator.granted(ctx)) {
            val request = CancellationSignal()
            try {
                Locator.locate(ctx, request) {
                    if (it.elapsedRealtimeNanos >= (fix?.elapsedRealtimeNanos ?: 0L)) fix = it
                }
                delay(30_000)
            } finally {
                request.cancel()
            }
        }
        fix = null
    }
    // Expire the cached fix even if all providers stay silent and the screen is idle.
    LaunchedEffect(fix) {
        val stamp = fix?.elapsedRealtimeNanos ?: return@LaunchedEffect
        val remaining = FIX_LIFETIME_NS - (SystemClock.elapsedRealtimeNanos() - stamp)
        delay((remaining + 999_999L) / 1_000_000L)
        if (fix?.elapsedRealtimeNanos == stamp) fix = null
    }
    return fix?.takeIf { recentFix(it.elapsedRealtimeNanos, SystemClock.elapsedRealtimeNanos()) }
}

@Composable
fun LineScreen(
    net: Network,
    lineId: Int,
    fromStop: Int?,
    live: LiveStore,
    resumed: Boolean,
    onBack: () -> Unit,
    openStop: (Int) -> Unit,
) {
    val line = net.line(lineId) ?: return
    var dir by rememberSaveable(lineId) { mutableStateOf(fromStop?.let(line::directionAt) ?: 0) }
    var picked by rememberSaveable(lineId, dir) { mutableStateOf<Int?>(null) }
    var times by remember(lineId) { mutableStateOf<Timetable?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            now = System.currentTimeMillis()
        }
    }
    LaunchedEffect(lineId, resumed) { if (resumed) live.followBuses(net) }
    LaunchedEffect(lineId, resumed) { if (resumed) live.timetable(lineId)?.let { times = it } }

    // Only the routes that run today, busiest first; the one serving his stop is picked for him.
    val routes = remember(line, dir, times) {
        val all = line.dirs[dir]
        val n = { r: Route -> times?.get(r.id)?.size ?: 0 }
        all.filter { n(it) > 0 }.ifEmpty { all }.sortedByDescending(n)
    }
    val route = routes.firstOrNull { it.id == picked } ?: routes.firstOrNull { fromStop in it.stops } ?: routes.first()

    // One reading covers every stop of the route: minutes next to each, and at his.
    LaunchedEffect(route.id, resumed) { if (resumed) live.followStops(route.stops, 10_000) }

    val fix = rememberFix(resumed)
    val granted = Locator.granted(LocalContext.current)
    val approximate = fix != null && !Locator.precise(LocalContext.current)
    val mine = myStopOn(net, route, fix.takeUnless { approximate }, fromStop)
    val target = mine?.stop
    val reading = target?.let { live.stops[it] }
    val eta = reading?.data?.firstOrNull { it.line == lineId }?.let { left(it.minutes, reading.at, now) }

    val buses = live.buses.data.orEmpty().filter { it.line.id == lineId }
    val onWay = buses.filter { it.dir == dir }
    // Where each bus is on the route shown (it may be running a variant that shares these streets).
    val spots = remember(buses, route) {
        onWay.mapNotNull { b ->
            if (b.route === route) b to b.m
            else route.path.snap(b.point, b.v.heading.takeIf { b.v.kmh > 5 })?.takeIf { it.off < 40 }?.let { b to it.m }
        }
    }
    val stopM = route.path.stopM
    val after = spots.groupBy { (_, m) -> stopM.indexOfLast { it <= m + 15 }.coerceAtLeast(0) }
    val targetM = target?.let { stopM.getOrNull(route.stops.indexOf(it)) }
    val focus = targetM?.let { t -> spots.filter { it.second <= t + 15 }.maxByOrNull { it.second }?.first?.id }

    val listState = rememberLazyListState()
    LaunchedEffect(route.id, target) {
        val i = route.stops.indexOf(target ?: fromStop)
        if (i > 2) listState.scrollToItem(i - 2)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Atrás") } },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LineBadge(line, BadgeSize.Normal)
                        Spacer(Modifier.width(10.dp))
                        Text(line.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
            )
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(top = pad.calculateTopPadding())) {
            if (!line.circular) PrimaryTabRow(selectedTabIndex = dir) {
                line.dirs.indices.forEach { d ->
                    Tab(selected = d == dir, onClick = { dir = d }, text = {
                        Text("→ ${if (d == dir) route.to else line.towards(d)}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    })
                }
            }
            if (routes.size > 1) {
                var open by remember { mutableStateOf(false) }
                Row(
                    Modifier.fillMaxWidth().clickable { open = true }.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(route.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Otros recorridos", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 12.dp))
                    DropdownMenu(open, { open = false }) {
                        routes.forEach { r ->
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(r.name, fontWeight = if (r === route) FontWeight.Bold else FontWeight.Normal)
                                        times?.get(r.id)?.size?.let { Dim(if (it == 1) "1 salida hoy" else "$it salidas hoy") }
                                    }
                                },
                                onClick = { picked = r.id; open = false },
                            )
                        }
                    }
                }
            }
            when {
                mine != null -> ComingToYou(net, mine, reading, eta, now)
                approximate -> EtaNote("Ubicación aproximada. Elige una parada.")
                granted && fix == null -> EtaNote("Sin ubicación. Puedes elegir una parada.")
                granted -> EtaNote("Ninguna parada de esta línea cerca de ti")
            }
            BusMap(
                net = net, buses = buses, resumed = resumed, openStop = openStop,
                modifier = Modifier.fillMaxWidth().height(290.dp),
                line = line, dir = dir, route = route, other = line.dirs.getOrNull(1 - dir)?.firstOrNull(),
                highlight = target ?: fromStop, me = fix?.let { GeoPoint(it.latitude, it.longitude) }, focusBus = focus,
            )
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp)) {
                val age = ((now - live.buses.at) / 1000).coerceAtLeast(0)
                val back = (buses.size - onWay.size).let { if (it == 0) "" else " · $it de vuelta (en claro)" }
                Text(
                    when {
                        live.buses.data == null -> if (live.buses.failed) "Sin conexión con Stela. Reintentando…" else "Buscando buses…"
                        onWay.isEmpty() -> "Ningún bus en este sentido ahora$back"
                        else -> "${onWay.size} ${if (onWay.size == 1) "bus" else "buses"} en este sentido$back · hace $age s"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                times?.let { t ->
                    val clock = remember(now / 30_000) { LocalTime.now(Api.MADRID).let { it.hour * 60 + it.minute } }
                    val next = t[route.id].orEmpty().filter { it >= clock }
                    Text(
                        if (next.isEmpty()) "No hay más salidas hoy"
                        else (if (line.circular) "Próximas salidas: " else "Salidas de ${route.from}: ") + next.take(4).joinToString(" · ", transform = ::hhmm),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            LazyColumn(
                Modifier.fillMaxSize(),
                state = listState,
                contentPadding = PaddingValues(bottom = pad.calculateBottomPadding() + 24.dp),
            ) {
                itemsIndexed(route.stops) { i, sid ->
                    val st = live.stops[sid]
                    StopOnLine(
                        net = net, line = line, stopId = sid,
                        first = i == 0, last = i == route.stops.lastIndex,
                        highlight = sid == (target ?: fromStop),
                        minutes = st?.data?.firstOrNull { it.line == lineId }?.let { left(it.minutes, st.at, now) },
                        buses = after[i].orEmpty().map { (_, m) -> ((stopM.getOrNull(i + 1) ?: m) - m).toInt() to (m <= stopM[i] + 15) },
                        onClick = { openStop(sid) },
                    )
                }
            }
        }
    }
}

@Composable
private fun EtaNote(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/** "Llega a ti en 4 min 11:42", then the stop and the walk there. */
@Composable
private fun ComingToYou(net: Network, mine: MyStop, reading: Live<List<Arrival>>?, eta: Int?, now: Long) {
    val name = net.stop(mine.stop)?.name ?: "Parada ${mine.stop}"
    val gps = mine.meters != null
    val walk = walkMinutes(mine.meters)
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 12.dp, end = 16.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Place, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        when {
                            eta != null && eta <= 0 -> if (gps) "Llegando a tu parada" else "Llegando"
                            eta != null -> (if (gps) "Llega a ti en " else "Llega en ") + "$eta min"
                            reading?.data == null && reading?.failed == true -> "Stela no responde, reintentando…"
                            reading?.data == null -> "Mirando cuándo llega…"
                            else -> "Ningún bus hacia aquí ahora"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (eta != null && eta <= 2) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                    )
                    if (eta != null && eta > 0) {
                        Spacer(Modifier.width(8.dp))
                        Text(clockAt(now, eta), style = MaterialTheme.typography.bodyMedium, color = dim, maxLines = 1)
                    }
                }
                Text(
                    when {
                        !gps -> name
                        walk == 0 -> "Estás en $name"
                        else -> "$name · a ${distText(mine.meters)}, ~$walk min andando"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = dim,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (gps && eta != null && walk > eta) Text(
                    "No llegas andando a ese",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

/** [buses]: those between this stop and the next, as (metres to the next stop, still at this one). */
@Composable
private fun StopOnLine(
    net: Network,
    line: Line,
    stopId: Int,
    first: Boolean,
    last: Boolean,
    highlight: Boolean,
    minutes: Int?,
    buses: List<Pair<Int, Boolean>>,
    onClick: () -> Unit,
) {
    val stop = net.stop(stopId)
    val color = Color(strokeColor(line.color))
    val surface = MaterialTheme.colorScheme.surface
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.width(56.dp).fillMaxHeight()) {
                val x = size.width / 2
                val cy = size.height / 2
                val w = 6.dp.toPx()
                if (!first) drawLine(color, Offset(x, 0f), Offset(x, cy), w)
                if (!last || buses.isNotEmpty()) drawLine(color, Offset(x, cy), Offset(x, size.height), w)
                if (highlight) {
                    drawCircle(color, 10.dp.toPx(), Offset(x, cy))
                    drawCircle(surface, 4.dp.toPx(), Offset(x, cy))
                } else {
                    drawCircle(surface, 6.dp.toPx(), Offset(x, cy))
                    drawCircle(color, 6.dp.toPx(), Offset(x, cy), style = Stroke(3.dp.toPx()))
                }
            }
            Column(Modifier.weight(1f).padding(end = 8.dp, top = 8.dp, bottom = 8.dp), verticalArrangement = Arrangement.Center) {
                Text(
                    stop?.name ?: "Parada $stopId",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (highlight) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val others = stop?.let(net::linesAt).orEmpty().filter { it.id != line.id }
                if (others.isNotEmpty()) FlowRow(
                    Modifier.padding(top = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    others.forEach { LineBadge(it, BadgeSize.Small) }
                }
            }
            if (minutes != null) Text(
                if (minutes <= 0) "ya" else "$minutes min",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (highlight) FontWeight.Bold else FontWeight.Medium,
                color = if (minutes <= 2) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 16.dp),
            )
        }
        buses.forEach { (toNext, atStop) ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(56.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.fillMaxSize()) {
                        val x = size.width / 2
                        drawLine(color, Offset(x, 0f), Offset(x, if (last) size.height / 2 else size.height), 6.dp.toPx())
                    }
                    Box(Modifier.size(28.dp).background(Color(line.color), CircleShape), contentAlignment = Alignment.Center) {
                        Image(
                            painterResource(R.drawable.ic_bus),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            colorFilter = ColorFilter.tint(onColorFor(Color(line.color))),
                        )
                    }
                }
                Text(
                    when {
                        atStop || last -> "Bus en la parada"
                        toNext > 30 -> "Bus a ${distText(toNext)} de la siguiente"
                        else -> "Bus llegando a la siguiente"
                    },
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
fun LinesScreen(net: Network, onBack: () -> Unit, openLine: (Int) -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Atrás") } },
                title = { Text("Líneas") },
            )
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = pad.calculateTopPadding(), bottom = pad.calculateBottomPadding() + 24.dp),
        ) {
            items(net.sortedLines, key = { it.id }) { line ->
                Row(
                    Modifier.fillMaxWidth().clickable { openLine(line.id) }.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LineBadge(line, BadgeSize.Large)
                    Spacer(Modifier.width(14.dp))
                    Text(line.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                HorizontalDivider(Modifier.padding(start = 88.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            }
            item {
                Dim(
                    "App no oficial, sin relación con Stela Bus, Monbus ni el Concello. Los datos son los de bus.stela.gal; mapas © colaboradores de OpenStreetMap.",
                    Modifier.padding(16.dp),
                )
            }
        }
    }
}

/** Every bus in the city; tap one for its line. Stops show when zoomed in. */
@Composable
fun CityMapScreen(
    net: Network,
    live: LiveStore,
    resumed: Boolean,
    onBack: () -> Unit,
    openStop: (Int) -> Unit,
    openLine: (Int) -> Unit,
) {
    LaunchedEffect(resumed) { if (resumed) live.followBuses(net) }
    val fix = rememberFix(resumed)
    val n = live.buses.data?.size
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Atrás") } },
                title = {
                    Text(
                        when {
                            n == null -> if (live.buses.failed) "Sin conexión con Stela" else "Buscando buses…"
                            n == 1 -> "1 bus en la calle"
                            else -> "$n buses en la calle"
                        },
                    )
                },
            )
        },
    ) { pad ->
        BusMap(
            net = net, buses = live.buses.data.orEmpty(), resumed = resumed, openStop = openStop,
            modifier = Modifier.fillMaxSize().padding(top = pad.calculateTopPadding()),
            me = fix?.let { GeoPoint(it.latitude, it.longitude) },
            openBus = { openLine(it.line.id) },
        )
    }
}
