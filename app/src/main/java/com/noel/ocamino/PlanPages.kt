package com.noel.ocamino

import java.time.LocalTime

internal fun Route.servesLeg(from: Int, to: Int): Boolean {
    val i = stops.indexOf(from)
    return i in 0 until stops.lastIndex && to in stops.subList(i + 1, stops.size)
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
