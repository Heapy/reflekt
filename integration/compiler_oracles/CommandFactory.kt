package boundary

import io.heapy.reflekt.Reflekt

annotation class Command
interface Message
@Command class Submit(val label: String = "untitled", val count: Int = 1) : Message {
    fun summary() = "$label:$count"
}

fun main(args: Array<String>) {
    val reference = args.single() == "oracle"
    val types = if (reference) listOf(Submit::class) else Reflekt.annotatedWith(Command::class)
    val implementations = if (reference) listOf(Submit::class) else Reflekt.subtypesOf(Message::class)
    val lookup = if (reference) Submit::class else Reflekt.findClass("boundary.Submit")
    val type = if (reference) Submit::class else Reflekt.classOf<Submit>()
    val selected = listOf(types.single(), implementations.single(), lookup).map { it == type }

    val build: (String, Int) -> Submit = if (reference) ::Submit else Reflekt.constructor<Submit, (String, Int) -> Submit>()
    val direct = build("urgent", 7)
    val empty = if (reference) Submit() else Reflekt.createInstance<Submit>()
    val named = if (reference) Submit(label = "bulk") else Reflekt.createInstance<Submit>(mapOf("label" to "bulk"))
    var calls = 0
    fun resolve(): Any = if (++calls == 1) Reflekt.UseDefault else 3
    val resolved = if (reference) {
        resolve()
        Submit(count = resolve() as Int)
    } else Reflekt.createInstance<Submit> { resolve() }
    val commands = listOf(direct, empty, named, resolved).map { it.summary() }
    println("commands.register|$selected|$commands|$calls")
}
