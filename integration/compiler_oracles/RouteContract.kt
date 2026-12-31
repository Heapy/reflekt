package boundary

import external.Board
import external.Phase
import external.Region
import external.Route
import external.Step
import kotlin.reflect.KClass

@Route
class Standard

@Route(phases = [])
class Priority

@Route(steps = [])
class Express

private fun compare(owner: KClass<*>, expected: Route): String {
    val routes = owner.annotations.filterIsInstance<Route>()
    return routes.map { actual ->
        val text = actual.toString()
        listOf(actual == expected, actual.hashCode() == expected.hashCode(),
            "phases=" in text, "steps=" in text)
    }.toString()
}

fun main() {
    val stages = arrayOf(Phase.START)
    val steps = arrayOf(Step(arrayOf(Region.EAST)))
    val result = listOf(
        compare(Standard::class, Route(stages, steps)),
        compare(Priority::class, Route(emptyArray(), steps)),
        compare(Express::class, Route(stages, emptyArray())),
    )
    println("route.contract|${Board.version}|$result")
}
