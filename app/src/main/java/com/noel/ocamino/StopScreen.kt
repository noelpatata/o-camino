@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.noel.ocamino

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
fun StopScreen(
    net: Network,
    stopId: Int,
    favs: Favourites,
    live: LiveStore,
    resumed: Boolean,
    onBack: () -> Unit,
    openLine: (Int, Int?) -> Unit,
) {
    val ctx = LocalContext.current
    val stop = net.stop(stopId)
    LaunchedEffect(stopId, resumed) {
        if (resumed) live.followStops(listOf(stopId), 5_000)
    }
    val now by produceState(System.currentTimeMillis(), resumed) {
        value = System.currentTimeMillis()
        while (resumed) {
            delay(1000)
            value = System.currentTimeMillis()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Atrás") } },
                title = {
                    Column {
                        Text(stop?.name ?: "Parada $stopId", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "Parada $stopId",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    if (stop != null) IconButton(onClick = {
                        val uri = Uri.parse("geo:${stop.lat},${stop.lon}?q=${stop.lat},${stop.lon}(${Uri.encode(stop.name)})")
                        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                    }) { Icon(Icons.Filled.Place, "Mapa") }
                    val fav = favs.has(stopId)
                    IconButton(onClick = { favs.toggle(stopId) }) {
                        Icon(
                            Icons.Filled.Star,
                            if (fav) "Quitar de favoritas" else "Añadir a favoritas",
                            tint = if (fav) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                        )
                    }
                },
            )
        },
    ) { pad ->
        val st = live.stops[stopId]
        // Re-evaluate expiry on the clock tick as well as when a request completes.
        val data = st?.let { remember(it, now) { it.freshArrivals() } }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 12.dp, end = 12.dp,
                top = pad.calculateTopPadding() + 4.dp, bottom = pad.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when {
                data == null && st?.failed == true -> item { Dim("Sin datos recientes de STELA. Reintentando…", Modifier.padding(8.dp)) }
                data == null -> item { Dim("Cargando…", Modifier.padding(8.dp)) }
                data.isEmpty() -> item { Dim("Sin previsiones de llegada ahora mismo.", Modifier.padding(8.dp)) }
                else -> items(data) { la ->
                    ArrivalCard(net, la, stopId, st.at) { openLine(la.line, stopId) }
                }
            }
            // The local network is still useful when predictions are unavailable.
            val idle = if (stop == null) emptyList() else net.linesAt(stop).filter { line ->
                data.orEmpty().none { it.line == line.id }
            }
            if (idle.isNotEmpty()) item {
                Column(Modifier.padding(top = 12.dp, start = 4.dp)) {
                    Dim(if (data == null) "Líneas de esta parada" else "Sin previsión de llegada")
                    FlowRow(
                        Modifier.padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        idle.forEach { l -> LineBadge(l, modifier = Modifier.clickable { openLine(l.id, stopId) }) }
                    }
                }
            }
            if (st != null && st.at > 0) item {
                val s = ((now - st.at) / 1000).coerceAtLeast(0)
                Text(
                    if (data == null) "Última lectura hace $s s" else if (s < 5) "Consultado ahora" else "Consultado hace $s s",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 16.dp, start = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun ArrivalCard(net: Network, a: Arrival, stopId: Int, fetchedAt: Long, onClick: () -> Unit) {
    val line = net.line(a.line)
    val accent = if (a.minutes <= 2) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            LineBadge(line, BadgeSize.Large)
            Spacer(Modifier.width(14.dp))
            Text(
                line?.headingFrom(stopId) ?: "Línea ${a.line}",
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    if (a.minutes <= 0) "Ya" else "${a.minutes}",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = accent,
                )
                if (a.minutes > 0) Text(
                    "min · ${clockAt(fetchedAt, a.minutes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
