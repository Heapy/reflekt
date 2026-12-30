package boundary

private val events = mutableListOf<String>()

enum class Gate { OPEN; init { events += "gate" } }
enum class Seal { GOLD; init { events += "seal" } }

annotation class Access(val gate: Gate)
annotation class Label(val seals: Array<Seal> = [Seal.GOLD])
annotation class Mark(val label: Label = Label())

fun post(@Access(Gate.OPEN) name: String, @Mark copies: Int = 1, urgent: Boolean = false): String {
    events += "post"
    return "$name/$copies/$urgent"
}

fun main() {
    val submit = ::post
    val slots = submit.parameters
    val initial = events.toList()
    val order = submit.call("one", 4, true)
    val direct = events.toList()
    val last = slots.last().annotations.size
    val loaded = events.toList()
    val marks = slots[1].annotations.filterIsInstance<Mark>().flatMap { it.label.seals.toList() }
    val gates = slots[0].annotations.filterIsInstance<Access>().map { it.gate }
    val automatic = submit.callBy(mapOf(slots.first() to "two"))
    println("post|$initial|$order:$direct|$last:$loaded|$gates:$marks|$automatic:$events")
}
