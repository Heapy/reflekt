package boundary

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

fun main() {
    val samples = listOf(
        read(Reader()::count), read(Writer()::count), read(Selector()::count),
        read(Verifier()::count), read(Dispenser()::count),
    )
    println("gates|$samples")
}
