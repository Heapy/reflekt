package boundary

import external.Board
import external.Route
import external.Step

@Route(phases = [], steps = [Step([])])
class Request

fun main() {
    // The dependency can change its defaults after this caller is compiled.
    // Observe initialization separately from the explicitly supplied empty arrays.
    val before = Board.events.toList()
    val routes = Request::class.annotations.filterIsInstance<Route>()
    val after = Board.events.sorted()
    val supplied = routes.map { route -> route.phases.size to route.steps.map { it.regions.size } }
    val implicit = Standard::class.annotations.filterIsInstance<Route>().single()
    val partial = Custom::class.annotations.filterIsInstance<Route>().single()
    val updates = listOf(implicit, partial).map { route ->
        route.phases.toList() to route.steps.map { it.regions.toList() }
    }
    println("live.policy|${Board.version}|$before|$after|$supplied|$updates")
}

@Route
class Standard

@Route(phases = [])
class Custom
