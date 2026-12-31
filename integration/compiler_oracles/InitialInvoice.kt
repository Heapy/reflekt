@file:JvmName("Packing")

package external

object Events {
    val items = mutableListOf<String>()
}

enum class Zone { EAST; init { Events.items += "zone" } }
enum class Service { FAST; init { Events.items += "service" } }
enum class Label { GIFT; init { Events.items += "label" } }

annotation class Carrier(val mode: Service)
annotation class Crate(val labels: Array<Label>, val count: Int = 1)

fun manifest(rule: Carrier) = rule.mode.name
fun packing(crate: Crate) = "${crate.count}:${crate.labels.toList()}"

open class PriceBook<T>
