package boundary

import kotlin.reflect.KClass
import kotlin.reflect.full.staticFunctions
import kotlin.reflect.full.staticProperties

private val events = mutableListOf<String>()

enum class Phase {
    COLD, WARM;

    init { events += name }
}

private class Vault {
    class Hidden
}

annotation class Token(
    val type: KClass<*> = Array<Vault.Hidden>::class,
    val codes: Array<Phase> = [Phase.COLD],
)

annotation class State(
    val item: Token = Token(),
    val history: Array<Token> = [Token()],
    val codes: Array<Phase> = [Phase.WARM],
)

@State(item = Token(codes = []), history = [Token(codes = [])], codes = [])
internal class Row

fun main() {
    val before = events.toList()
    val state = Row::class.annotations.filterIsInstance<State>().single()
    val initialized = events.toList()
    val copy = state.history
    copy[0] = Token(String::class)
    val fresh = state.history.single().type.java.componentType?.simpleName
    val token = state.item.type.java.componentType?.simpleName
    val count = state.codes.size + state.item.codes.size + state.history.single().codes.size
    val type = Phase::class
    val methods = type.staticFunctions.associateBy { it.name }
    val all = (methods.getValue("values").call() as Array<*>).toList()
    val selected = methods.getValue("valueOf").call("WARM")
    val fields = type.staticProperties.map { it.name }.sorted()
    println("annotation.defaults|$before|$initialized|$token:$fresh|$count|${Row::class.visibility}|" +
        "${Row::class.qualifiedName}|$all|$selected|$fields|" + delivery(Delivery::class))
}

enum class Delivery {
    MAIL, PICKUP;

    init { events += name }
}

@Suppress("UNCHECKED_CAST")
private fun delivery(type: KClass<*>): String {
    events.clear()
    val lookup = type.staticFunctions.single { it.name == "valueOf" } as (Any?) -> Any
    val before = events.toList()
    try {
        events += "accepted:${lookup(1)}"
    } catch (_: IllegalArgumentException) {
        // A bad argument still triggers initialization of the static owner.
    }
    val rejected = events.toList()
    val value = lookup("MAIL")
    return "$before:$rejected:$value:$events"
}
