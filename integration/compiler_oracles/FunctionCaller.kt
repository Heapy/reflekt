package boundary

import io.heapy.reflekt.Reflekt
import io.heapy.reflekt.resolution.indexedFunction
import kotlin.reflect.KFunction

fun main(args: Array<String>) {
    val function: (String) -> String = ::keep
    val entries = if (args.single() == "oracle") listOf(function as KFunction<*>, ::join)
        else Reflekt.topLevelFunctions().map { indexedFunction(it) }
    val observed = entries.sortedBy { it.name }.map { entry ->
        entry.name + entry.parameters.map { it.name }
    }
    println("binary.arguments|$observed")
}
