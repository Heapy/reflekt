package boundary

import io.heapy.reflekt.Reflekt
import io.heapy.reflekt.resolution.indexedFunction

fun main(args: Array<String>) {
    val oracle = args.single() == "oracle"
    val types = if (oracle) listOf(First::class, Last::class) else Reflekt.types()
    val names = types.map { it.simpleName }.sortedBy { it }
    val entries = if (oracle) (0..96).toList() else Reflekt.topLevelFunctions().map { indexedFunction(it).call() as Int }
    println("index.parts|$names|${entries.size}|${entries.sum()}|${entries.sorted() == (0..96).toList()}")
}
