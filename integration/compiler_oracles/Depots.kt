package boundary

import kotlin.jvm.JvmDefaultWithoutCompatibility
import kotlin.reflect.KClass

private val events = mutableListOf<String>()

interface Depot<T> {
    val label: String
    fun route(number: T): String = "$label-$number".also { events += it }
}

open class Warehouse : Depot<Int> {
    override val label = "warehouse"
}

class LoadingBay : Warehouse()

@JvmDefaultWithoutCompatibility
class Counter : Depot<Int> {
    override val label = "counter"
}

class Vendor<T> : Depot<T> {
    override val label = "vendor"
}

private fun read(owner: KClass<*>, receiver: Any): String {
    val route = owner.members.singleOrNull { it.name == "route" } ?: return "missing"
    val parameters = route.parameters
    val ownerMatches = parameters.first().type.classifier == owner
    val result = route.call(receiver, 1)
    val named = route.callBy(mapOf(parameters.last() to 2, parameters.first() to receiver))
    return "$ownerMatches:$result:$named"
}

private fun foreign(owner: KClass<*>): String = try {
    read(owner, Vendor<Int>())
} catch (_: IllegalArgumentException) {
    "rejected"
}

fun main() {
    val routing = listOf(
        read(Warehouse::class, Warehouse()), read(LoadingBay::class, Warehouse()),
        read(Counter::class, Counter()), foreign(Warehouse::class),
        foreign(LoadingBay::class), read(Counter::class, Vendor<Int>()),
    )
    println("depot|$routing|$events")
}
