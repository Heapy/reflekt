package boundary

import io.heapy.reflekt.Reflekt
import io.heapy.reflekt.resolution.indexedFunction
import kotlin.reflect.KFunction
import kotlin.reflect.KFunction1

fun main(args: Array<String>) {
    val number: KFunction1<Int, Int> = ::deliver
    val text: KFunction1<String, String> = ::deliver
    val keys = listOf<KFunction<*>>(number, text, String::sendTo)
    val oracle = args.single() == "oracle"
    val functions = if (oracle) keys else Reflekt.topLevelFunctions()
    val routes = functions.associateWith { it.name }
    val calls = keys.mapIndexed { index, key ->
        val route = functions.singleOrNull { key == it && it == key && it.hashCode() == key.hashCode() }
        val fn = route?.let { if (oracle) it else indexedFunction(it) }
        val result = when (index) {
            0 -> fn?.call(6)
            1 -> fn?.call("ready")
            else -> fn?.call("ok", "user")
        }
        "${routes[key]}=$result"
    }
    println("messages.routes|${functions.size}|${routes.size}|$calls")
}
