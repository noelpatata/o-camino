@file:OptIn(ExperimentalLayoutApi::class)

package com.noel.ocamino

import android.Manifest
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
fun HomeScreen(
    net: Network,
    favs: Favourites,
    routes: SavedRoutes,
    live: LiveStore,
    resumed: Boolean,
    query: String,
    onQuery: (String) -> Unit,
    openPlan: (Place?, Place) -> Unit,
    newRoute: () -> Unit,
    openStop: (Int) -> Unit,
    openLine: (Int, Int?) -> Unit,
    openLines: () -> Unit,
    openMap: () -> Unit,
) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("ocamino", Context.MODE_PRIVATE) }
    var granted by remember(resumed) { mutableStateOf(Locator.granted(ctx)) }
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        granted = res.values.any { it }
    }
    val perms = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    // First launch: ask straight away, nearby stops are half the point of the home screen.
    LaunchedEffect(Unit) {
        if (!granted && !prefs.getBoolean("askedLocation", false)) {
            prefs.edit().putBoolean("askedLocation", true).apply()
            askLocation.launch(perms)
        }
    }
    val fix = rememberFix(resumed && granted)
    val near = remember(net, fix) { fix?.let { net.nearest(it.latitude, it.longitude) }.orEmpty() }
    val farAway = (near.firstOrNull()?.second ?: 0) > 3000
    // Without a position in Santiago the screen still shows live times: the busiest stops in the centre.
    val main = remember(net) { net.known() }
    val noPlace = fix == null || farAway
    val approximate = !noPlace && !Locator.precise(ctx)
    val nearShown = when {
        noPlace -> main.map { it to null }
        approximate -> near.map { it.first to null }
        else -> near
    }.filter { it.first.id !in favs.ids }
    // His position in ~100 m steps, so GPS jitter doesn't ask for everything again.
    val lat = fix?.takeIf { !farAway }?.let { Math.round(it.latitude * 1000) / 1000.0 }
    val lon = fix?.takeIf { !farAway }?.let { Math.round(it.longitude * 1000) / 1000.0 }
    val shownRoutes = routes.list.map { it.facing(lat, lon) }.distinct()
    val requests = shownRoutes.associateWith { it.request(lat, lon) }
    val searches = requests.values.filterNotNull().distinct()
    LaunchedEffect(searches, resumed, query.isBlank(), live.planDay) {
        if (resumed && query.isBlank()) live.followPlans(searches)
    }
    val boards = searches.mapNotNull { request ->
        live.plans[request]?.fresh(maxAgeMs = 120_000L)?.trips?.firstOrNull()
            ?.legs?.firstOrNull { it.line != null }?.fromStop
    }
    val watched = (boards + favs.ids.toList() + nearShown.map { it.first.id }).distinct()
    // One request covers every card on screen.
    LaunchedEffect(watched, resumed, query.isBlank()) {
        if (resumed && query.isBlank()) live.followStops(watched, 10_000)
    }

    // Search and home are different lists: never carry one's scroll position into the other,
    // and every new query starts at the top (it used to open scrolled to the bottom).
    val searching = query.isNotBlank()
    val q = query.trim()
    val lookUpPlace = q.length >= 3 && !q.all(Char::isDigit)
    var places by remember(q) { mutableStateOf(if (lookUpPlace) Known.first(q, emptyList()) else emptyList()) }
    var searchingPlaces by remember(q) { mutableStateOf(lookUpPlace) }
    var placeSearchFailed by remember(q) { mutableStateOf(false) }
    // Typing 691 should not force two large layouts for 6 and 69 before the last keystroke.
    var ready by remember(q) { mutableStateOf(q.length !in 1..2 || !q.all(Char::isDigit)) }
    LaunchedEffect(q) {
        if (!ready) {
            delay(150)
            ready = true
        }
        if (!lookUpPlace) return@LaunchedEffect
        delay(350) // until he stops typing
        val result = live.places(q)
        placeSearchFailed = result.isFailure
        places = Known.first(q, result.getOrDefault(emptyList())).take(5)
        searchingPlaces = false
    }
    val lines = remember(net, q, ready) { if (ready && searching) net.searchLines(q) else emptyList() }
    val stops = remember(net, q, ready) { if (ready && searching) net.searchStops(q) else emptyList() }
    val listState = remember(q) { LazyListState() }

    Scaffold(
        topBar = { SearchBarRow(query, onQuery) },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().imePadding(),
            state = listState,
            contentPadding = PaddingValues(
                start = 12.dp, end = 12.dp,
                top = pad.calculateTopPadding(), bottom = pad.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(if (searching) 0.dp else 8.dp),
        ) {
            if (searching) {
                if (places.isNotEmpty()) item { SectionTitle("Ir a") }
                items(places) { p -> PlaceRow(p) { openPlan(null, p) } }
                if (ready && lines.isEmpty() && stops.isEmpty() && places.isEmpty()) item {
                    val message = when {
                        searchingPlaces -> "Buscando…"
                        placeSearchFailed -> "No se ha podido buscar el lugar."
                        else -> "Nada con \"${query.trim()}\""
                    }
                    Dim(message, Modifier.padding(16.dp))
                }
                if (lines.isNotEmpty()) item { SectionTitle("Líneas") }
                items(lines, key = { "l${it.id}" }) { line ->
                    Row(
                        Modifier.fillMaxWidth().clickable { openLine(line.id, null) }.padding(horizontal = 8.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LineBadge(line, BadgeSize.Large)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            line.title,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (stops.isNotEmpty()) item { SectionTitle("Paradas") }
                items(stops, key = { "s${it.id}" }) { stop ->
                    StopResultRow(net, stop, favs.has(stop.id)) { openStop(stop.id) }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                }
                return@LazyColumn
            }

            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(Known.all) { k -> AssistChip(onClick = { openPlan(null, k.place) }, label = { Text(k.short, maxLines = 1) }) }
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BigButton("Mapa en vivo", "Todos los buses", Icons.Filled.Place, Modifier.weight(1f), openMap)
                    BigButton("Líneas", "Buses y horarios", Icons.AutoMirrored.Filled.List, Modifier.weight(1f), openLines)
                }
            }

            item { SectionTitle("Mis rutas") }
            items(shownRoutes, key = { "r$it" }) { r ->
                RouteCard(net, r, live, requests[r]) { openPlan(r.from, r.to) }
            }
            item {
                OutlinedButton(onClick = newRoute, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.Add, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Añadir una ruta")
                }
            }

            if (favs.ids.isNotEmpty()) {
                item { SectionTitle("Favoritas") }
                items(favs.ids.toList(), key = { "f$it" }) { id ->
                    net.stop(id)?.let { stop ->
                        val distance = fix?.takeIf { Locator.precise(ctx) }?.let { distanceM(it.latitude, it.longitude, stop.lat, stop.lon) }
                        StopCard(net, stop, live, distance) { openStop(id) }
                    }
                }
            }

            item { SectionTitle(if (noPlace) "Paradas principales" else "Cerca de ti") }
            if (!granted) item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Activa la ubicación para ver las paradas que tienes al lado.")
                        Spacer(Modifier.padding(4.dp))
                        FilledTonalButton(onClick = { askLocation.launch(perms) }) { Text("Activar ubicación") }
                    }
                }
            } else if (fix == null) item { Dim("Sin ubicación. Puedes elegir una parada.", Modifier.padding(start = 4.dp)) }
            else if (approximate) item { Dim("Ubicación aproximada. Comprueba la parada.", Modifier.padding(start = 4.dp)) }
            items(nearShown, key = { "n${it.first.id}" }) { (stop, d) -> StopCard(net, stop, live, d) { openStop(stop.id) } }

            if (favs.ids.isEmpty()) item {
                Dim("Abre una parada y toca ★ para tenerla siempre arriba.", Modifier.padding(start = 4.dp, top = 12.dp))
            }
        }
    }
}

private const val MAX_ROWS = 6

@Composable
private fun BigButton(title: String, sub: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = modifier) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

@Composable
private fun SearchBarRow(query: String, onQuery: (String) -> Unit) {
    val kb = LocalSoftwareKeyboardController.current
    // Opaque, or the list shows through it while scrolling.
    Surface(color = MaterialTheme.colorScheme.background) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextField(
            value = query,
            onValueChange = onQuery,
            modifier = Modifier.weight(1f),
            placeholder = { Text("¿A dónde vas?") },
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            trailingIcon = {
                if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(Icons.Filled.Clear, "Borrar") }
            },
            singleLine = true,
            shape = RoundedCornerShape(28.dp),
            colors = TextFieldDefaults.colors(
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
            ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { kb?.hide() }),
        )
    }
    }
}

@Composable
fun PlaceRow(p: Place, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Place, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(p.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (p.detail.isNotEmpty()) Text(
                p.detail, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StopResultRow(net: Network, stop: Stop, fav: Boolean, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stop.name,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (fav) Icon(Icons.Filled.Star, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = 6.dp))
            Text("${stop.id}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val lines = net.linesAt(stop)
        if (lines.isNotEmpty()) {
            FlowRow(
                Modifier.padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                lines.forEach { LineBadge(it, BadgeSize.Small) }
            }
        }
    }
}

// Opposite sides of a street can both be within the accuracy of the GPS fix.
internal fun stopLocation(id: Int, distance: Int?): String = buildString {
    append("Parada $id")
    if (distance != null) {
        append(if (distance < 10) " · a menos de 10 m" else " · a ${distText(distance)}")
        if (distance in 41..3000) append(" · ${walkMinutes(distance)} min andando")
    }
}

@Composable
fun StopCard(net: Network, stop: Stop, live: LiveStore, distance: Int?, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(
                stop.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                stopLocation(stop.id, distance),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            val st = live.stops[stop.id]
            val data = st?.freshArrivals()
            when {
                data == null && st?.failed == true -> Dim("Sin datos recientes")
                data == null -> Dim("Cargando…")
                data.isEmpty() -> Dim("Sin previsiones de llegada")
                else -> Column {
                    val shown = data.take(MAX_ROWS)
                    shown.forEach { ArrivalRow(net.line(it.line), it.minutes, st.at, net.line(it.line)?.headingFrom(stop.id)) }
                    if (data.size > shown.size) Dim(
                        "y ${data.size - shown.size} líneas más",
                        Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

/** One of his routes: the next bus to catch for it, live. */
@Composable
private fun RouteCard(net: Network, r: SavedRoute, live: LiveStore, request: PlanRequest?, onClick: () -> Unit) {
    val p = request?.let { live.plans[it] }
    val plan = p?.fresh(maxAgeMs = 120_000L)
    val trip = plan?.trips?.firstOrNull()
    val bus = trip?.legs?.firstOrNull { it.line != null }
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(
                "${r.from?.name ?: "Donde estoy"} → ${r.to.name}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            when {
                request == null -> Dim("Elige el punto de partida")
                live.needsOrigin(request) -> Dim("No hay paradas cerca del origen. Toca para cambiarlo.")
                p?.failed == true -> Dim("No se ha podido actualizar la ruta")
                plan == null -> Dim("Buscando el mejor bus…")
                trip == null -> Dim("Ningún bus te lleva ahora")
                bus == null -> Dim("Andando llegas antes: ${trip.minutes} min")
                else -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LineBadge(net.line(bus.line!!))
                        Spacer(Modifier.width(12.dp))
                        val soon = net.line(bus.line)?.minutesForTrip(bus, live)
                        Text(
                            when {
                                soon == null -> "a las ${bus.leaves}"
                                soon <= 0 -> "llegando"
                                else -> "$soon min"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (soon != null && soon <= 2) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.weight(1f))
                        Dim("llegas ${trip.arrives}")
                    }
                    Dim("En ${bus.fromName}", Modifier.padding(top = 4.dp))
                    if (bus.towards.isNotBlank()) Dim("Dirección: ${bus.towards}")
                }
            }
        }
    }
}
