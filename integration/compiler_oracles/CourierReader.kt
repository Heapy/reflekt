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
    val loaded = State.events.toList()
    val kinds = listOf(item::class, Quantity::class, Parcel::class, Route::class).map {
        "${it.isData}:${it.isFinal}:${it.isAbstract}"
    }
    println("directory|$name:$cold|$closed:$header|$inherited:$path|$route:$format:$loaded|$kinds")
}

abstract class Quantity : Number()
data class Parcel(val units: Int)
enum class Route {
    LOCAL { override val days = 1 };
    abstract val days: Int
}
