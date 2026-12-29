package boundary

import kotlin.reflect.full.declaredMemberFunctions

private val events = mutableListOf<String>()

class Ticket(val row: Int, val zone: String) {
    companion object {
        init { events += "open" }
    }
    init { events += "$zone$row" }

    fun move(offset: Long): Long {
        events += "move$offset"
        return row + offset
    }
}

private inline fun invalid(block: () -> Unit) {
    try {
        block()
        events += "accepted"
    } catch (_: IllegalArgumentException) {
        // A bad argument must prevent entry into user code.
    }
}

@Suppress("UNCHECKED_CAST")
fun main() {
    val factory = Ticket::class.constructors.single()
    val create = factory as Function2<Any?, Any?, Ticket>
    val before = events.toList()
    invalid { create("wrong", "N") }
    val start = events.toList()
    invalid { create(1, 2) }
    val ticket = create(3.toByte(), "E")
    val method = Ticket::class.declaredMemberFunctions.single()
    val move = method as Function2<Any?, Any?, *>
    invalid { move("other", 1) }
    invalid { move(ticket, 2.5) }
    val first = move(ticket, 4.toShort())
    val second = method.call(ticket, 5)
    println("ticket.sales|$before|$start|$first|$second|$events")
}
