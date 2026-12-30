package boundary

import kotlin.reflect.KClass

enum class Route {
    RAIL, AIR;
    override fun toString() = "via-" + name.lowercase()
}

class Depot {
    class Entry
    annotation class Schedule(val value: Route)
    annotation class Tag
}

annotation class Hops(val value: Array<Route>)
annotation class Stop(val value: KClass<*>)
annotation class Stations(val value: Array<KClass<*>>)

@Depot.Schedule(Route.RAIL)
@Hops([Route.RAIL, Route.AIR])
@Stop(Depot.Entry::class)
@Stations([Depot.Entry::class, Depot::class])
@Depot.Tag
class Terminal

fun main() {
    val labels = Terminal::class.annotations
    val legacy = Runtime.version().feature() < 19
    val owner = if (legacy) "boundary.Depot\$" else "boundary.Depot."
    val rail = if (legacy) "via-rail" else "RAIL"
    val air = if (legacy) "via-air" else "AIR"
    val matches = listOf(
        labels.filterIsInstance<Depot.Schedule>().single().toString() == "@${owner}Schedule($rail)",
        labels.filterIsInstance<Hops>().single().toString() == "@boundary.Hops({$rail, $air})",
        labels.filterIsInstance<Stop>().single().toString() == "@boundary.Stop(${owner}Entry.class)",
        labels.filterIsInstance<Stations>().single().toString() == "@boundary.Stations({${owner}Entry.class, boundary.Depot.class})",
        labels.filterIsInstance<Depot.Tag>().single().toString() == "@${owner}Tag()",
    )
    println("transit|$matches")
}
