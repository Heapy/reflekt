package boundary

import kotlin.reflect.full.declaredMemberFunctions

private val events = mutableListOf<String>()

object Sink {
    @JvmStatic fun emit(value: String = "default".also { events += "evaluate" }): String {
        events += value
        return value.uppercase()
    }
}

fun main() {
    val handler = Sink::class.declaredMemberFunctions.single()
    val receiver = handler.parameters.first()
    val direct = handler.call(Sink, "input")
    val implicit = handler.callBy(mapOf(receiver to Sink))
    // Invalid registrations must not trigger the default producer or publish an event.
    for (owner in listOf(null, "unrelated")) {
        try {
            val returned = handler.callBy(mapOf(receiver to owner))
            events += "accepted:$returned"
        } catch (_: IllegalArgumentException) {
            // Expected for a missing object instance.
        }
    }
    println("sink.emissions|$direct|$implicit|$events")
}
