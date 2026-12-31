package boundary

import kotlin.reflect.KProperty0

private val events = mutableListOf<String>()
enum class Store { MAIN; init { events += "store" } }
enum class Room { FIRST; init { events += "room" } }
enum class Desk { EAST; init { events += "desk" } }
enum class Line { UP; init { events += "line" } }
enum class Gate { EXIT; init { events += "gate" } }
enum class Seat { WINDOW; init { events += "seat" } }
enum class Row { LAST; init { events += "row" } }

annotation class Warehouse(val value: Store = Store.MAIN)
annotation class Area(val value: Room)
annotation class Counter(val value: Desk)
annotation class Service(val value: Line)
annotation class Ticket(val value: Gate = Gate.EXIT)
annotation class Choice(val value: Seat)
annotation class Group(val value: Row)
@Retention(AnnotationRetention.BINARY) annotation class Stamp

class Stock {
    @get:Stamp val count = 1

    companion object {
        @field:Warehouse val region = 7
        @get:Stamp val total get() = region
    }
}

interface Stop {
    @get:Stamp val limit get() = 2

    companion object {
        @field:Area(Room.FIRST) val floor = 5
        @field:Counter(Desk.EAST) const val WINDOW = 6
        @get:Stamp val doors get() = floor
    }
}

interface Shuttle {
    @get:Stamp val limit get() = 3

    companion object {
        @JvmField @field:Service(Line.UP) val active = 1
    }
}

class Tickets {
    @get:Stamp val count = 4

    companion object {
        @JvmStatic fun sell(@Ticket amount: Int) = amount
    }
}

class Seats {
    @get:Stamp val count = 5

    companion object {
        @get:JvmStatic @get:Choice(Seat.WINDOW) val first get() = 1
    }
}

class Rows {
    @get:Stamp val count = 6

    companion object {
        @JvmStatic @setparam:Group(Row.LAST) var length = 9
    }
}

private fun read(property: KProperty0<Int>): String {
    val value = property.get()
    val count = property.getter.annotations.size
    return "$value:$count:${events.sorted()}"
}

fun main() {
    val stop: Stop = object : Stop {}
    val shuttle: Shuttle = object : Shuttle {}
    val checks = listOf(
        read(Stock.Companion::total), read(Stock()::count),
        read(stop::limit), read(Stop.Companion::doors),
        read(shuttle::limit), read(Tickets()::count),
        read(Seats()::count), read(Rows()::count),
    )
    println("station|$checks")
}
