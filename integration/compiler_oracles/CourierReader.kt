package boundary

import external.*
import kotlin.reflect.KClass
import kotlin.reflect.full.allSuperclasses

class Courier : Transport(), Channel {
    override fun send() = "ready"
}

private fun discover(type: KClass<*>) =
    type.allSuperclasses.map { it.simpleName }.sortedBy { it }

fun main() {
    val item = Courier()
    val name = item::class.simpleName
    val cold = State.events.toList()
    val closed = Courier::class.isFinal
    val header = State.events.toList()
    val inherited = discover(item::class)
    val path = State.events.toList()
    val route = Courier::class.members.single { it.name == "send" }.call(item)
    val format = Format::class.isFinal
    println("directory|$name:$cold|$closed:$header|$inherited:$path|$route:$format:${State.events}")
}
