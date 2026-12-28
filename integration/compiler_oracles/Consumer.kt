package boundary

import io.heapy.reflekt.Reflekt
import kotlin.reflect.full.isSubclassOf

private var receivers = 0

private fun base() = Event::class.also { receivers++ }

fun main(args: Array<String>) {
    val type = base()
    val found = if (args.single() == "oracle") {
        listOf(Draft::class, Ready::class, Unrelated::class).filter { it.isSubclassOf(type) }
    } else {
        Reflekt.subtypesOf(type)
    }
    val names = found.map { it.qualifiedName }.sortedBy { it }
    println("binary.descendants|$receivers|$names")
}
