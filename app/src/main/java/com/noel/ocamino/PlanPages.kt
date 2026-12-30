package com.noel.ocamino

import java.time.LocalTime
import java.time.ZonedDateTime

// A one-hour step back can be the end of summer time, not the start of a new day.
internal fun crossesMidnight(from: String, to: String): Boolean {
    val first = from.substringBefore(':').toIntOrNull() ?: return false
    val next = to.substringBefore(':').toIntOrNull() ?: return false
    return first - next > 12
}

internal fun Leg.schedulePassed(now: ZonedDateTime): Boolean {
    val day = departureDay ?: return false
    val end = runCatching { LocalTime.parse(arrives) }.getOrNull() ?: return day < now.toLocalDate()
    val arrivalDay = if (crossesMidnight(leaves, arrives)) day.plusDays(1) else day
    val arrival = arrivalDay.atTime(end).atZone(Api.MADRID).withLaterOffsetAtOverlap()
    return !now.isBefore(arrival.plusMinutes(1))
}

internal fun Route.servesLeg(from: Int, to: Int): Boolean {
    val i = stops.indexOf(from)
    return i in 0 until stops.lastIndex && to in stops.subList(i + 1, stops.size)
}

/** One pole can appear twice. The trip's stop count includes the alighting stop. */
internal fun Route.visitIndex(stop: Int, planned: Leg? = null): Int? {
    val first = stops.indexOf(stop)
    if (first < 0) return null
    if (first == stops.lastIndexOf(stop)) return first
    // A loop's final visit is for alighting only.
    val visits = (first until stops.lastIndex).filter { stops[it] == stop }
    if (visits.size == 1) return first
    if (planned == null || planned.routeId != id || planned.fromStop != stop ||
        planned.toStop == null || planned.stops <= 0) return null
    return visits.singleOrNull { stops.getOrNull(it + planned.stops) == planned.toStop }
}

// The stop feed has no trip ID. Do not promise the next bus goes to a particular branch.
internal fun Line.allBranchesReach(leg: Leg): Boolean {
    val from = leg.fromStop ?: return false
    val to = leg.toStop ?: return false
    val possible = routes.filter { it.canBoardAt(from) }
    return leg.line == id && possible.isNotEmpty() && possible.all { it.servesLeg(from, to) }
}

internal fun Line.plannedRoute(leg: Leg): Route? {
    val from = leg.fromStop ?: return null
    if (leg.line != id) return null
    return routes.firstOrNull { r ->
        r.id == leg.routeId && r.canBoardAt(from) && (leg.toStop == null || r.servesLeg(from, leg.toStop))
    }
}

internal enum class PlanError { TEMPORARY, NO_STOPS_NEAR_ORIGIN }

/** One origin, destination and Madrid date. Once paging starts, polling must not replace the list. */
internal data class PlanPages(
    val trips: List<Trip>? = null,
    val later: String? = null,
    val extended: Boolean = false,
    val loadingMore: Boolean = false,
    val error: PlanError? = null,
) {
    val failed get() = error != null
    val needsOrigin get() = error == PlanError.NO_STOPS_NEAR_ORIGIN
    val recommendFirst get() = !failed && !extended && !trips.isNullOrEmpty()
    val confirmedEmpty get() = !failed && !loadingMore && trips?.isEmpty() == true

    private fun failure(result: Result<Plan>) = copy(
        loadingMore = false,
        error = if (result.exceptionOrNull() is Api.NoStopsNearOrigin) PlanError.NO_STOPS_NEAR_ORIGIN else PlanError.TEMPORARY,
    )

    fun refreshed(at: LocalTime, result: Result<Plan>): PlanPages {
        if (extended || needsOrigin) return this
        val plan = result.getOrNull() ?: return failure(result)
        return PlanPages(plan.trips, plan.nextAfter(at))
    }

    fun requestMore(cursor: String): PlanPages {
        if (needsOrigin || loadingMore || cursor != later) return this
        return copy(extended = true, loadingMore = true, error = null)
    }

    fun receivedMore(cursor: String, result: Result<Plan>): PlanPages {
        if (!loadingMore || cursor != later) return this
        val plan = result.getOrNull() ?: return failure(result)
        return copy(
            trips = (trips.orEmpty() + plan.trips).distinct(),
            later = plan.nextAfter(LocalTime.parse(cursor)),
            loadingMore = false,
        )
    }

    // STELA sends only an HH:mm in "siguiente". A clock that wraps cannot be requested as today.
    private fun Plan.nextAfter(at: LocalTime) = later?.takeIf {
        it.length == 5 && runCatching { LocalTime.parse(it) > at }.getOrDefault(false)
    }
}
