package com.noel.ocamino

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class RouteLabelsTest {
    private val data = File("src/main/assets/red.json").readText()
    private val net = Network.parse(data)
    private fun line(code: String) = net.lines.single { it.code == code }

    @Test fun shortenedVariantRunsFromSusanaToTheTanatorio() {
        val eight = line("8")
        val full = eight.routes.single { it.id == 74 }
        val short = eight.routes.single { it.id == 75 }
        assertEquals(full.stops.drop(1), short.stops)
        assertEquals(617, short.stops.first())
        assertEquals(620, short.stops.last())
        assertEquals("Susana - Lamas - Vilares Tanatorio", short.name)
        assertEquals("Susana", short.from)
        assertEquals("Vilares Tanatorio", short.to)
        assertEquals("→ Tanatorio", eight.headingFrom(196))
        assertEquals("→ Susana", eight.headingFrom(620))
    }

    @Test fun oppositeStopOrderKeepsTheReturnLabel() {
        val full = line("8").routes.single { it.id == 74 }
        val back = Route(75, "Vilares Tanatorio - Lamas - Susana", full.stops.drop(1).reversed(), "", net::stop)
        assertEquals(back.name, back.orderedLabel(listOf(full, back)).name)
    }

    @Test fun oneHeadingPerTerminalKeepsDistinctBranches() {
        assertEquals("→ Camiño dos Vilares / Tanatorio", line("8").headingFrom(691))
        assertEquals("→ Pol. Costa Vieja", line("3").headingFrom(228))
        assertEquals("→ Os Tilos", line("6").headingFrom(247))
        assertEquals("→ Noval / Vilamaior / Bando / San Marcos", line("6").headingFrom(341))
        assertEquals("→ Noval / Vilamaior / Bando", line("6").headingFrom(570))
    }

    @Test fun airportDirectionsAndCircularTitlesArePreserved() {
        assertEquals("→ Hórreo (Estación Intermodal)", line("2").headingFrom(634))
        assertEquals("→ Aeropuerto", line("2").headingFrom(638))
        for (line in net.lines.filter { it.circular }) {
            val r = line.routes.first()
            assertEquals(r.name, line.title)
            assertEquals(r.name, line.headingFrom(r.stops.first()))
        }
    }

    @Test fun otherRouteNamesKeepTheFeedOrder() {
        val lines = JSONObject(data).getJSONArray("lines")
        for (i in 0 until lines.length()) {
            val raw = lines.getJSONObject(i)
            val routes = raw.getJSONArray("routes")
            val line = line(raw.getString("code"))
            for (j in 0 until routes.length()) {
                val route = routes.getJSONObject(j)
                val id = route.getInt("id")
                if (line.code == "8" && id == 75) continue
                val expected = route.getString("name").replace("( ", "(").replace(" )", ")").replace(Regex("\\s+"), " ").trim()
                assertEquals("Route $id", expected, line.routes.single { it.id == id }.name)
            }
        }
    }
}
