package boundary

import kotlin.reflect.KParameter

private val events = StringBuilder()

private fun text(value: Any?): String = when (value) {
    null -> "-"
    is String -> value
    else -> "?"
}

private fun next(value: Any?, suffix: Char): String {
    events.append(suffix)
    return text(value) + suffix
}

class Draft(
    val sender: Any? = try { next("", 'S') } finally { events.append('!') },
    val label: Any? = run { next(sender, 'L') },
) {
    companion object {
        init { events.append('C') }
    }

    fun send(to: Any? = next(label, 'T'), line: Any? = next(to, 'M')): String {
        events.append('.')
        return listOf(sender, label, to, line).joinToString("/", transform = ::text)
    }
}

fun main() {
    val create = Draft::class.constructors.single()
    val send = Draft::class.members.single { it.name == "send" }
    val constructor = create.parameters
    val (receiver, to, line) = send.parameters
    val responses = (0..3).map { flags ->
        val initial = mutableMapOf<KParameter, Any?>()
        if (flags and 1 != 0) initial[constructor[0]] = null
        if (flags and 2 != 0) initial[constructor[1]] = "A"
        val args = mutableMapOf<KParameter, Any?>(receiver to create.callBy(initial))
        if (flags and 2 != 0) args[to] = null
        if (flags and 1 != 0) args[line] = "B"
        send.callBy(args)
    }
    println("draft|$responses|$events")
}
