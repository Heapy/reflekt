package boundary

import io.heapy.reflekt.portable.catalogOf
import kotlin.reflect.full.isSubclassOf

class Listed

fun main(args: Array<String>) {
    class Local
    val entries = if (args.single() == "oracle") {
        listOf(Listed::class).filter { it.isSubclassOf(Local::class) }
    } else {
        catalogOf(Listed::class).subtypesOf(Local::class).map { it.type }
    }
    println("portable.local|" + entries.map { it.simpleName })
}
