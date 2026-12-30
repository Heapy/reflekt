package boundary

private var entries = 0

interface Depot<T> {
    val label: String
    fun route(number: T, zone: String = label) = "$zone-$number".also { entries++ }
}

open class Warehouse : Depot<Int> { override val label = "local" }
class Vendor<T> : Depot<T> { override val label = "vendor" }

private fun attempt(call: () -> Any?) = try {
    call()
} catch (_: IllegalArgumentException) {
    "rejected"
}

fun main() {
    val route = Warehouse::class.members.single { it.name == "route" }
    val (receiver, number, zone) = route.parameters
    val other = Vendor<Int>()
    val direct = attempt { route.call(other, 1, "direct") }
    val named = attempt { route.callBy(mapOf(receiver to other, number to 2, zone to "named")) }
    val omitted = route.callBy(mapOf(receiver to other, number to 3))
    println("$direct|$named|$omitted|$entries")
}
