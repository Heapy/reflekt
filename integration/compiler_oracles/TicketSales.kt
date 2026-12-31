package boundary

import kotlin.reflect.KClass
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
    val calls = events.toList()
    println("ticket.sales|$before|$start|$first|$second|$calls|" + entries())
}

@JvmInline value class Count(val value: Int)
@JvmInline value class Code(val value: String)
@JvmInline value class Size(val count: Count)
@JvmInline value class Pending(val count: Count?)

class Single(val value: Count) {
    companion object { init { events += "open" } }
    init { events += "built" }
}

class Maybe(val value: Count?) {
    companion object { init { events += "open" } }
    init { events += "built" }
}

class Text(val value: Code) {
    companion object { init { events += "open" } }
    init { events += "built" }
}

class Tag(val value: Code?) {
    companion object { init { events += "open" } }
    init { events += "built" }
}

class Stock(val value: Size?) {
    companion object { init { events += "open" } }
    init { events += "built" }
}

class Order(val value: Pending?) {
    companion object { init { events += "open" } }
    init { events += "built" }
}

@Suppress("UNCHECKED_CAST")
private fun checkEntry(type: KClass<*>, valid: ((Any?) -> Any) -> Any): String {
    events.clear()
    val create = type.constructors.single() as (Any?) -> Any
    val before = events.toList()
    invalid { create(false) }
    val rejected = events.toList()
    valid(create)
    return "$before:$rejected:$events"
}

private fun entries() = listOf(
    checkEntry(Single::class) { it(Count(1)) },
    checkEntry(Maybe::class) { it(Count(2)) },
    checkEntry(Text::class) { it(Code("one")) },
    checkEntry(Tag::class) { it(Code("two")) },
    // Full rejects a supplied nullable nested wrapper. Enter this owner directly after the invalid call.
    checkEntry(Stock::class) { Stock(Size(Count(3))) },
    checkEntry(Order::class) { it(null) },
)
