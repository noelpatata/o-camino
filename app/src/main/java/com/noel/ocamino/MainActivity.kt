package com.noel.ocamino

import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

sealed interface Screen {
    data object Home : Screen
    data object AllLines : Screen
    data object CityMap : Screen
    data class PlanPage(val from: Place?, val to: Place) : Screen
    data object NewRoute : Screen
    data class StopPage(val id: Int) : Screen
    data class LinePage(
        val id: Int, val stop: Int?, val leg: Leg? = null, val bus: BusSelection? = null,
    ) : Screen
}

class MainActivity : ComponentActivity() {
    // Live times only poll while the app is on screen.
    private val resumed = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val favs = Favourites(this)
        val live = LiveStore()
        val routes = SavedRoutes(this)
        setContent {
            CaminoTheme {
                var net by remember { mutableStateOf<Network?>(null) }
                val ctx = LocalContext.current
                LaunchedEffect(Unit) {
                    // Cache and asset reads, decoding and validation must not block the first frame.
                    net = withContext(Dispatchers.IO) { Network.load(ctx) }
                }
                val network = net
                if (network != null) {
                    LaunchedEffect(resumed.value, live.planDay) {
                        if (!resumed.value) return@LaunchedEffect
                        delay(4000) // let the first live times go first
                        while (true) {
                            val current = net ?: return@LaunchedEffect
                            try {
                                withContext(Dispatchers.IO) { Network.refreshIfStale(ctx, current) }?.let { net = it }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w("OCamino", "network refresh: $e")
                            }
                            delay(3_600_000L)
                        }
                    }
                    App(network, favs, routes, live, resumed.value)
                } else {
                    Surface {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Cargando paradas…") }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumed.value = true
    }

    override fun onPause() {
        resumed.value = false
        super.onPause()
    }
}

@Composable
fun App(net: Network, favs: Favourites, routes: SavedRoutes, live: LiveStore, resumed: Boolean) {
    val stack = remember { mutableStateListOf<Screen>(Screen.Home) }
    // A prediction can expire between polls, including while the next request is in flight.
    LaunchedEffect(live, resumed) {
        while (resumed) {
            live.expireReadings(System.currentTimeMillis())
            delay(1_000)
        }
    }
    var query by rememberSaveable { mutableStateOf("") }
    BackHandler(enabled = stack.size > 1) { stack.removeAt(stack.lastIndex) }
    val back = { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    val openStop = { id: Int -> stack.add(Screen.StopPage(id)); Unit }
    val openLine = { id: Int, stop: Int? -> stack.add(Screen.LinePage(id, stop)); Unit }

    when (val s = stack.last()) {
        Screen.Home -> HomeScreen(
            net, favs, routes, live, resumed, query, { query = it },
            openPlan = { from, to -> stack.add(Screen.PlanPage(from, to)) },
            newRoute = { stack.add(Screen.NewRoute) },
            openStop = openStop,
            openLine = openLine,
            openLines = { stack.add(Screen.AllLines) },
            openMap = { stack.add(Screen.CityMap) },
        )
        Screen.AllLines -> LinesScreen(net, onBack = { back() }, openLine = { openLine(it, null) })
        Screen.CityMap -> CityMapScreen(net, live, resumed, onBack = { back() }, openStop = openStop) { bus ->
            stack.add(Screen.LinePage(bus.line.id, null, bus = bus.selection()))
        }
        is Screen.PlanPage -> PlanScreen(
            net, s.from, s.to, routes, live, resumed, onBack = { back() },
            // The origin belongs to this journey, even while a child line page is visible.
            onOriginChange = { origin -> stack[stack.lastIndex] = s.copy(from = origin) },
        ) { leg ->
            leg.line?.let { stack.add(Screen.LinePage(it, leg.fromStop, leg)) }
        }
        Screen.NewRoute -> NewRouteScreen(live, onBack = { back() }) { r ->
            if (routes.find(r) == null) routes.toggle(r)
            back()
        }
        is Screen.StopPage -> StopScreen(net, s.id, favs, live, resumed, onBack = { back() }, openLine = openLine)
        is Screen.LinePage -> LineScreen(
            net, s.id, s.stop, live, resumed, onBack = { back() }, openStop = openStop,
            planned = s.leg, selectedBus = s.bus,
        )
    }
}

@Composable
fun CaminoTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
