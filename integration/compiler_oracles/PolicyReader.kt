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
    println("live.policy|${Board.version}|$before|$after|$supplied")
}
