@file:OptIn(ExperimentalMaterial3Api::class)

package com.noel.ocamino

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.abs

/** Which bus to take to [to], from where he is or from a place he types. */
@Composable
fun PlanScreen(
    net: Network,
    start: Place?,
    to: Place,
    routes: SavedRoutes,
    live: LiveStore,
    resumed: Boolean,
    onBack: () -> Unit,
    onOriginChange: (Place?) -> Unit,
    openLine: (Leg) -> Unit,
) {
    val granted = Locator.granted(LocalContext.current)
    var choosing by remember(start, to) { mutableStateOf(false) }
    val fix = rememberFix(resumed && granted && (start == null || choosing))
    val here = fix?.takeIf { granted && distanceM(it.latitude, it.longitude, 42.8782, -8.5448) < 20_000 }
    val approximate = here != null && !Locator.precise(LocalContext.current)
    // ~100 m steps, so GPS jitter doesn't ask again.
    val from = start?.let { it.lat to it.lon } ?: here?.let { Math.round(it.latitude * 1000) / 1000.0 to Math.round(it.longitude * 1000) / 1000.0 }
    // Keep the picker open if a GPS fix arrives while the passenger is typing.
    LaunchedEffect(resumed, from, granted, fix != null, choosing) {
        if (!resumed || from != null || choosing) return@LaunchedEffect
        if (granted && fix == null) delay(8_000)
        choosing = true
    }
    val canCancel = choosing && from != null
    BackHandler(canCancel) { choosing = false }

    // Paging pauses the automatic search. Still roll over at midnight, or immediately on resume.
    var clock by remember(resumed) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(resumed) {
        while (resumed) {
            delay(60_000L - clock % 60_000L)
            clock = System.currentTimeMillis()
        }
    }
    val day = serviceTime(clock).toLocalDate()
    var pages by remember(from, to, day, resumed) { mutableStateOf(PlanPages()) }
    var retry by remember { mutableIntStateOf(0) }
    val active = resumed && !choosing && !pages.needsOrigin
    LaunchedEffect(from, to, day, active, pages.extended, pages.loadingMore, retry) {
        if (from == null || !active) return@LaunchedEffect
        val cursor = if (pages.loadingMore) pages.later else null
        if (pages.extended && cursor == null) return@LaunchedEffect
        while (true) {
            val now = serviceTime(System.currentTimeMillis())
            if (now.toLocalDate() != day) return@LaunchedEffect
            val result = live.plan(from.first, from.second, to, cursor, day)
            currentCoroutineContext().ensureActive()
            if (LocalDate.now(Api.MADRID) != day) return@LaunchedEffect
            if (cursor != null) {
                pages = pages.receivedMore(cursor, result)
                return@LaunchedEffect
            }
            pages = pages.refreshed(now.toLocalTime(), result)
            if (pages.needsOrigin) return@LaunchedEffect
            delay(60_000)
        }
    }
    // Live minutes at the stops where he gets on.
    val boards = pages.trips.orEmpty().flatMap { t -> t.legs.filter { it.line != null }.mapNotNull { it.fromStop } }.distinct()
    LaunchedEffect(boards, active, pages.failed) { if (active && !pages.failed) live.followStops(boards, 10_000) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { if (canCancel) choosing = false else onBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Atrás")
                    }
                },
                title = {
                    Column {
                        Text("A ${to.name}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "Desde " + (start?.name ?: if (approximate) "tu ubicación aproximada" else "donde estás"),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (!choosing) Text(
                                if (from == null) "Elegir origen" else "Cambiar",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.clickable { choosing = true }.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                },
                actions = {
                    val r = SavedRoute(start, to)
                    val saved = routes.find(r) != null
                    IconButton(onClick = { routes.toggle(r) }) {
                        Icon(
                            Icons.Filled.Star,
                            if (saved) "Quitar de Mis rutas" else "Guardar en Mis rutas",
                            tint = if (saved) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                        )
                    }
                },
            )
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = pad.calculateTopPadding() + 4.dp, bottom = pad.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (choosing) {
                item {
                    val current = if (approximate) "Desde mi ubicación aproximada" else "Desde donde estoy"
                    PlacePicker(live, "¿Desde dónde sales?", current.takeIf { here != null }) { onOriginChange(it); choosing = false }
                }
                return@LazyColumn
            }
            plannerNotice(day)?.let { text -> item { ServiceNotice(text) } }
            val list = pages.trips
            if (pages.needsOrigin) item {
                Dim("STELA no encuentra paradas cerca del origen.", Modifier.padding(8.dp))
                FilledTonalButton(onClick = { choosing = true }) { Text("Elegir otro origen") }
            } else if (pages.failed && !pages.extended) item {
                Dim(if (list == null) "No se ha podido buscar la ruta." else "No se ha podido actualizar la ruta.", Modifier.padding(8.dp))
                FilledTonalButton(onClick = { pages = PlanPages(); retry++ }) { Text("Reintentar") }
            }
            if (pages.failed && !list.isNullOrEmpty()) item { Dim("Resultados de la última búsqueda", Modifier.padding(8.dp)) }
            when {
                list == null && !pages.failed -> item {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator()
                        Spacer(Modifier.width(16.dp))
                        Dim(if (from == null) "Buscando dónde estás…" else "Buscando el mejor bus…")
                    }
                }
                pages.confirmedEmpty -> item { Dim("No hay ningún bus que te lleve ahora.", Modifier.padding(8.dp)) }
                list != null -> itemsIndexed(list) { i, t ->
                    TripCard(net, t, to, live, best = i == 0 && pages.recommendFirst, showLive = !pages.failed, openLine)
                }
            }
            if (pages.needsOrigin) return@LazyColumn
            val cursor = pages.later
            if (cursor != null) item {
                val retryMore = pages.extended && pages.failed
                if (retryMore) Dim("No se han podido consultar los siguientes buses.", Modifier.padding(8.dp))
                TextButton(enabled = !pages.loadingMore, onClick = { pages = pages.requestMore(cursor) }) {
                    val label = when {
                        pages.loadingMore -> "Buscando más buses…"
                        retryMore -> "Reintentar"
                        else -> "Ver buses más tarde"
                    }
                    Text(label)
                }
            }
            if (pages.extended && !pages.loadingMore) item {
                if (cursor == null && !list.isNullOrEmpty()) Dim("No hay más resultados para hoy.", Modifier.padding(8.dp))
                TextButton(onClick = { pages = PlanPages() }) { Text("Volver a los buses de ahora") }
            }
        }
    }
}

/** Type a place, tap it. [here]: also offers wherever the phone is (null). */
@Composable
private fun PlacePicker(live: LiveStore, label: String, here: String?, pick: (Place?) -> Unit) {
    var q by remember(label) { mutableStateOf("") }
    var found by remember(label) { mutableStateOf(emptyList<Place>()) }
    var message by remember(label) { mutableStateOf<String?>(null) }
    val query = q.trim()
    LaunchedEffect(label, query) {
        message = null
        found = if (query.isEmpty()) Known.all.map { it.place } else Known.first(query, emptyList())
        if (query.length < 3) return@LaunchedEffect
        delay(350)
        val r = live.places(query)
        currentCoroutineContext().ensureActive()
        if (q.trim() != query) return@LaunchedEffect
        found = Known.first(query, r.getOrDefault(emptyList())).take(6)
        if (found.isEmpty()) {
            message = if (r.isFailure) "No se ha podido buscar el lugar." else "No encuentro \"$query\" en Santiago"
        }
    }
    Column {
        OutlinedTextField(
            q, { q = it }, Modifier.fillMaxWidth(), label = { Text(label) },
            placeholder = { Text("Calle, edificio, hospital…") }, singleLine = true,
        )
        if (here != null) TextButton(onClick = { pick(null) }) { Text(here) }
        message?.let { Dim(it, Modifier.padding(8.dp)) }
        found.forEach { p -> PlaceRow(p) { pick(p) } }
    }
}

/** Two questions, from where and to where, and the route is on the home screen. */
@Composable
fun NewRouteScreen(live: LiveStore, onBack: () -> Unit, save: (SavedRoute) -> Unit) {
    var asked by remember { mutableStateOf(false) }
    var from by remember { mutableStateOf<Place?>(null) }
    BackHandler(asked) { asked = false }
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { if (asked) asked = false else onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Atrás") } },
                title = { Text("Nueva ruta") },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
            if (!asked) PlacePicker(live, "¿Desde dónde?", "Desde donde esté en cada momento") { from = it; asked = true }
            else {
                Dim("Desde ${from?.name ?: "donde estés"}", Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
                PlacePicker(live, "¿A dónde?", null) { to -> if (to != null) save(SavedRoute(from, to)) }
            }
        }
    }
}

@Composable
private fun TripCard(net: Network, t: Trip, to: Place, live: LiveStore, best: Boolean, showLive: Boolean, openLine: (Leg) -> Unit) {
    val bus = t.legs.firstOrNull { it.line != null }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Llegas a las ${t.arrives}",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (best) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Dim("${t.minutes} min")
            }
            Dim(if (bus == null) "Andando llegas antes que en bus" else "Sal a las ${t.leaves}")
            t.legs.forEach { l -> LegRow(net, l, to, live, first = showLive && l === bus, openLine) }
        }
    }
}

@Composable
private fun LegRow(net: Network, l: Leg, to: Place, live: LiveStore, first: Boolean, openLine: (Leg) -> Unit) {
    val click = if (l.line != null) Modifier.clickable { openLine(l) } else Modifier
    Row(Modifier.fillMaxWidth().then(click).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(56.dp)) {
            if (l.line != null) LineBadge(net.line(l.line)) else Dim("a pie")
        }
        Column(Modifier.weight(1f)) {
            if (l.line == null) {
                Text("Anda ${l.minutes} min hasta ${l.toName.ifEmpty { to.name }}", style = MaterialTheme.typography.bodyLarge)
            } else {
                val line = net.line(l.line)
                Text("Coge el ${line?.code ?: l.line} a las ${l.leaves}", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                if (l.towards.isNotBlank()) Dim("Dirección: ${l.towards}")
                val soon = if (first) line?.minutesForTrip(l, live) else null
                if (soon != null) Text(
                    if (soon <= 0) "Está llegando a la parada" else "En vivo: llega en $soon min",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Dim("En ${l.fromName}")
                Dim("Bájate en ${l.toName} (${if (l.stops == 1) "1 parada" else "${l.stops} paradas"}, ${l.arrives})")
            }
        }
    }
}

// A line-only prediction must match both the destination and the planned time.
// Keep the same rules on saved routes, the trip card and the line detail.
internal fun Line.minutesForTrip(leg: Leg, live: LiveStore, now: Long = System.currentTimeMillis()) =
    if (allBranchesReach(leg)) liveMinutes(leg, live, now) else null

/** Real minutes for the bus the plan means: only if the live one is close to its timetable time. */
fun liveMinutes(l: Leg, live: LiveStore, now: Long = System.currentTimeMillis()): Int? {
    val reading = l.fromStop?.let { live.stops[it] } ?: return null
    val m = reading.freshArrivals(now)?.firstOrNull { it.line == l.line }?.minutes ?: return null
    // Use the same instant as the stop card, even after the clock ticks over to the next minute.
    val arrival = serviceTime(reading.at + m * 60_000L)
    val day = l.departureDay ?: return m.takeIf { matchesDeparture(arrival.toLocalTime(), l.leaves) }
    val planned = runCatching { day.atTime(LocalTime.parse(l.leaves)) }.getOrNull() ?: return null
    // A clock time can occur twice in October. Neither occurrence is a bus on another day.
    return m.takeIf {
        Api.MADRID.rules.getValidOffsets(planned).any { offset ->
            abs(planned.toEpochSecond(offset) / 60 - arrival.toEpochSecond() / 60) <= 5
        }
    }
}

fun sameBus(now: LocalTime, liveMinutes: Int, planned: String): Boolean =
    matchesDeparture(now.plusMinutes(liveMinutes.toLong()), planned)

private fun matchesDeparture(arrival: LocalTime, planned: String): Boolean {
    val p = runCatching { LocalTime.parse(planned) }.getOrNull() ?: return false
    val d = abs(arrival.toSecondOfDay() / 60 - p.toSecondOfDay() / 60)
    return minOf(d, 1440 - d) <= 5
}
