package boundary

import kotlin.reflect.KClass

private val events = mutableListOf<String>()

enum class Gate { OPEN; init { events += name } }
annotation class Route(val value: String, val gates: Array<Gate> = [Gate.OPEN])

@Route("express", []) class Ticket
@Route("regular", []) class Receipt

private fun route(type: KClass<*>) = type.annotations.filterIsInstance<Route>().single()

fun main() {
    val cold = events.toList()
    val first = route(Ticket::class)
    val loaded = events.toList()
    val other = route(Receipt::class)
    val direct = Route("express", emptyArray())
    val label = first.toString()
    val valid = label == "@boundary.Route(value=\"express\", gates={})" ||
        label == "@boundary.Route(gates={}, value=\"express\")"
    val same = first == direct && direct == first && first.hashCode() == direct.hashCode()
    val keys = mapOf(first to 1, other to 2)
    println("delivery|$cold|$loaded|${first.gates.size}|$valid|$same|${first == other}|${keys[direct]}|$events")
}
