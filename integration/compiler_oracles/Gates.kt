package boundary

import kotlin.reflect.KMutableProperty0
import kotlin.reflect.KProperty0

private val events = mutableListOf<String>()

enum class Limit { DAILY; init { events += "limit" } }
enum class Permit { DAY; init { events += "permit" } }
enum class Mode { ON; init { events += "mode" } }
enum class Check { TICKET; init { events += "check" } }
enum class Ticket { LOCAL; init { events += "ticket" } }

annotation class Window(val value: Limit)
annotation class Entry(val value: Permit)
annotation class Control(val value: Mode)
annotation class Proof(val value: Check)
annotation class Tag(val value: Ticket)

@Retention(AnnotationRetention.BINARY)
annotation class Code

class Reader {
    @get:Code val count = 2
    @get:Window(Limit.DAILY) val time get() = 3
}

class Writer {
    @get:Code val count = 4
    @set:Entry(Permit.DAY) var day = 5
}

class Selector {
    @get:Code val count = 6
    @setparam:Control(Mode.ON) var choice = 7
}

class Verifier {
    @get:Code val count = 8
    @property:Proof(Check.TICKET) val pass = 9
}

class Dispenser {
    @get:Code val count = 10
    companion object {
        @JvmStatic @property:Tag(Ticket.LOCAL) var kind = 11
    }
}

private fun read(property: KProperty0<Int>): String {
    val result = property.getter.annotations.size
    return "$result:$events"
}

enum class Gate { EXIT; init { events += "gate" } }
enum class Seat { SIDE; init { events += "seat" } }
enum class Line { UP; init { events += "line" } }
enum class Door { LEFT; init { events += "door" } }

annotation class Access(val value: Gate)
annotation class Place(val value: Seat)
annotation class Route(val value: Line)
annotation class Exit(val value: Door)

object Station {
    @JvmStatic @property:Access(Gate.EXIT)
    var limit = 2
        get() = field.also { events += "read" + events.size }
        set(value) {
            events += "write" + events.size
            field = value
        }

    @JvmStatic @property:Place(Seat.SIDE)
    var row = 3

    @Route(Line.UP) fun queue() = 0
}

object Booth {
    @property:Exit(Door.LEFT)
    var side = 5
}

private fun drain() = events.sorted().joinToString(",").also { events.clear() }

private fun visit(field: KMutableProperty0<Int>, initial: Int): String {
    val before = drain()
    field.setter.call(initial)
    val writes = drain()
    val limit = field.callBy(emptyMap())
    val reads = drain()
    val count = field.annotations.size
    return "$before/$writes/$limit:$reads/$count:${drain()}"
}

fun main() {
    val samples = listOf(
        read(Reader()::count), read(Writer()::count), read(Selector()::count),
        read(Verifier()::count), read(Dispenser()::count),
    )
    events.clear()
    val active = visit(Station::limit, 6)
    val spare = visit(Station::row, 7)
    val companion = visit(Dispenser.Companion::kind, 8)
    val side = visit(Booth::side, 9)
    println("gates|$samples|$active|$spare|$companion|$side")
}
