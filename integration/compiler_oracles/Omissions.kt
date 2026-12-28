package boundary

import kotlin.reflect.KParameter

private val events = StringBuilder()

private fun display(value: Any?): String = when (value) {
    null -> "-"
    is String -> value
    else -> "?"
}

private fun field(prefix: Any?, name: Char): String {
    events.append(name)
    return display(prefix) + name
}

open class Defaults {
    open fun request(method: Any? = field("", 'M'), path: Any? = field(method, 'P'), query: Any? = field(path, 'Q')) =
        "base"
}

class Client : Defaults() {
    override fun request(method: Any?, path: Any?, query: Any?) =
        listOf(method, path, query).joinToString("/") { display(it) }
}

fun main() {
    val subject = Client()
    val action = Client::class.members.single { it.name == "request" }
    val supplied = listOf("X", null, Any())
    val responses = (0..7).map { mask ->
        val arguments = mutableMapOf<KParameter, Any?>(action.parameters.first() to subject)
        supplied.forEachIndexed { index, value ->
            if (mask and (1 shl index) != 0) arguments[action.parameters[index + 1]] = value
        }
        action.callBy(arguments)
    }
    println("request.omissions|$responses|[$events]")
}
