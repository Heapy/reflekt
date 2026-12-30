package boundary

import external.Board
import external.Market

class Shipping {
    @Market([])
    fun hold() = Unit
}

// K2 2.4 scans an entire JVM class on the first annotated method read.
class Delivery {
    @Market
    fun deliver() = Unit
}

fun main() {
    val cold = Board.events.toList()
    val held = Shipping::hold.annotations.filterIsInstance<Market>()
    val opened = Board.events.toList()
    val again = Shipping::hold.annotations.filterIsInstance<Market>()
    val route = Delivery::deliver.annotations.filterIsInstance<Market>()
    val supplied = held.map { it.regions.toList() }
    val defaults = route.map { it.regions.toList() }
    println("market|${Board.version}|$cold|$opened|$supplied|$defaults|${held == again}:${Board.events}")
}
