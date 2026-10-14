package com.blindassist.app.nav

data class RouteStep(
    val instruction: String,
    val distanceMeters: Int,
    val start: LatLng,
    val end: LatLng,
    val path: List<LatLng> = listOf(start, end),
)

data class Route(val steps: List<RouteStep>, val distanceMeters: Int, val durationSeconds: Int) {
    val destination: LatLng get() = steps.last().end
}

/** Tracks where the walker is along a route and decides when to speak the next step. */
class RouteProgress(
    val route: Route,
    private val stepReachedRadiusM: Double = 12.0,
    private val arrivedRadiusM: Double = 15.0,
    private val offRouteM: Double = 40.0,
    private val offRouteFixesNeeded: Int = 3,
) {
    sealed interface Event {
        data class NextStep(val step: RouteStep, val index: Int) : Event
        data object Arrived : Event
        data object OffRoute : Event
    }

    var stepIndex = 0
        private set
    var finished = false
        private set
    private var offRouteFixes = 0

    val currentStep: RouteStep get() = route.steps[stepIndex]

    fun update(p: LatLng): Event? {
        if (finished) return null
        if (Geo.distanceM(p, route.destination) <= arrivedRadiusM) {
            finished = true
            return Event.Arrived
        }

        val offBy = Geo.distanceToPolylineM(p, currentStep.path)
        if (offBy > offRouteM) {
            // The walker may simply be ahead of us on the next step.
            val next = route.steps.getOrNull(stepIndex + 1)
            if (next != null && Geo.distanceToPolylineM(p, next.path) <= offRouteM) {
                stepIndex++
                offRouteFixes = 0
                return Event.NextStep(next, stepIndex)
            }
            if (++offRouteFixes >= offRouteFixesNeeded) {
                offRouteFixes = 0
                return Event.OffRoute
            }
            return null
        }
        offRouteFixes = 0

        if (stepIndex < route.steps.lastIndex && Geo.distanceM(p, currentStep.end) <= stepReachedRadiusM) {
            stepIndex++
            return Event.NextStep(currentStep, stepIndex)
        }
        return null
    }
}
