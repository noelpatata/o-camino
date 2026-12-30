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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
    openLine: (Int, Int?) -> Unit,
) {
    val granted = Locator.granted(LocalContext.current)
    var typed by remember { mutableStateOf(start) }
    var choosing by remember { mutableStateOf(false) }
    val fix = rememberFix(resumed && (typed == null || choosing))
    val here = fix?.takeIf { distanceM(it.latitude, it.longitude, 42.8782, -8.5448) < 20_000 }
    val approximate = here != null && !Locator.precise(LocalContext.current)
    // ~100 m steps, so GPS jitter doesn't ask again.
    val from = typed?.let { it.lat to it.lon } ?: here?.let { Math.round(it.latitude * 1000) / 1000.0 to Math.round(it.longitude * 1000) / 1000.0 }
    // Keep the picker open if a fix arrives while the passenger is typing.
    LaunchedEffect(resumed, from, granted, fix != null, choosing) {
        if (!resumed || from != null || choosing) return@LaunchedEffect
        if (granted && fix == null) delay(8_000)
        choosing = true
    }

    var trips by remember(from) { mutableStateOf<List<Trip>?>(null) }
    var later by remember(from) { mutableStateOf<String?>(null) }
    var extended by remember(from) { mutableStateOf(false) }
    var failed by remember(from) { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(from, resumed, extended, retry, choosing) {
        if (from == null || !resumed || extended || choosing) return@LaunchedEffect
        while (true) {
            live.plan(from.first, from.second, to, null)
                .onSuccess { trips = it.trips; later = it.later; failed = false }
                .onFailure { failed = true }
            delay(60_000)
        }
    }
    // Live minutes at the stops where he gets on.
    val boards = trips.orEmpty().flatMap { t -> t.legs.filter { it.line != null }.mapNotNull { it.fromStop } }.distinct()
    LaunchedEffect(boards, resumed) { if (resumed) live.followStops(boards, 10_000) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Atrás") } },
                title = {
                    Column {
                        Text("A ${to.name}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "Desde " + (typed?.name ?: if (approximate) "tu ubicación aproximada" else "donde estás"),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (!choosing) Text(
                                "Cambiar",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.clickable { choosing = true }.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                },
                actions = {
                    val r = SavedRoute(typed, to)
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
                    PlacePicker(live, "¿Desde dónde sales?", current.takeIf { here != null }) { typed = it; choosing = false }
                }
                return@LazyColumn
            }
            val list = trips
            when {
                list == null && failed -> item {
                    Dim("No se ha podido buscar la ruta.", Modifier.padding(8.dp))
                    FilledTonalButton(onClick = { failed = false; retry++ }) { Text("Reintentar") }
                }
                list == null -> item {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator()
                        Spacer(Modifier.width(16.dp))
                        Dim(if (from == null) "Buscando dónde estás…" else "Buscando el mejor bus…")
                    }
                }
                list.isEmpty() -> item { Dim("No hay ningún bus que te lleve ahora.", Modifier.padding(8.dp)) }
                else -> itemsIndexed(list) { i, t -> TripCard(net, t, to, live, best = i == 0 && !extended, openLine) }
            }
            if (list != null && later != null) item {
                TextButton(onClick = {
                    val at = later
                    scope.launch {
                        if (from != null) live.plan(from.first, from.second, to, at).onSuccess { p ->
                            extended = true
                            trips = (trips.orEmpty() + p.trips).distinct()
                            later = p.later.takeIf { it != at }
                        }
                    }
                }) { Text("Ver buses más tarde") }
            }
        }
    }
}

/** Type a place, tap it. [here]: also offers wherever the phone is (null). */
@Composable
private fun PlacePicker(live: LiveStore, label: String, here: String?, pick: (Place?) -> Unit) {
    var q by remember(label) { mutableStateOf("") }
    var found by remember(label) { mutableStateOf(emptyList<Place>()) }
    var none by remember(label) { mutableStateOf(false) }
    LaunchedEffect(q) {
        none = false
        found = if (q.isBlank()) Known.all.map { it.place } else Known.first(q, emptyList())
        delay(350)
        if (q.trim().length < 3) {
            return@LaunchedEffect
        }
        val r = live.places(q.trim())
        found = Known.first(q, r.getOrDefault(emptyList())).take(6)
        none = found.isEmpty()
    }
    Column {
        OutlinedTextField(
            q, { q = it }, Modifier.fillMaxWidth(), label = { Text(label) },
            placeholder = { Text("Calle, edificio, hospital…") }, singleLine = true,
        )
        if (here != null) TextButton(onClick = { pick(null) }) { Text(here) }
        if (none) Dim("No encuentro \"${q.trim()}\" en Santiago", Modifier.padding(8.dp))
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
private fun TripCard(net: Network, t: Trip, to: Place, live: LiveStore, best: Boolean, openLine: (Int, Int?) -> Unit) {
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
            t.legs.forEach { l -> LegRow(net, l, to, live, first = l === bus, openLine) }
        }
    }
}

@Composable
private fun LegRow(net: Network, l: Leg, to: Place, live: LiveStore, first: Boolean, openLine: (Int, Int?) -> Unit) {
    val click = if (l.line != null) Modifier.clickable { openLine(l.line, l.fromStop) } else Modifier
    Row(Modifier.fillMaxWidth().then(click).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(56.dp)) {
            if (l.line != null) LineBadge(net.line(l.line)) else Dim("a pie")
        }
        Column(Modifier.weight(1f)) {
            if (l.line == null) {
                Text("Anda ${l.minutes} min hasta ${l.toName.ifEmpty { to.name }}", style = MaterialTheme.typography.bodyLarge)
            } else {
                Text("Coge el ${net.line(l.line)?.code} a las ${l.leaves}", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                val soon = if (first) liveMinutes(l, live) else null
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

/** Real minutes for the bus the plan means: only if the live one is close to its timetable time. */
fun liveMinutes(l: Leg, live: LiveStore): Int? {
    val m = l.fromStop?.let { live.stops[it] }?.data?.firstOrNull { it.line == l.line }?.minutes ?: return null
    return m.takeIf { sameBus(LocalTime.now(Api.MADRID), it, l.leaves) }
}

fun sameBus(now: LocalTime, liveMinutes: Int, planned: String): Boolean {
    val p = runCatching { LocalTime.parse(planned) }.getOrNull() ?: return false
    val d = abs((now.toSecondOfDay() / 60 + liveMinutes) % 1440 - p.toSecondOfDay() / 60)
    return minOf(d, 1440 - d) <= 5
}
