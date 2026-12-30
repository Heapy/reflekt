@file:JvmName("Packing")

package external

object Events {
    val items = mutableListOf<String>()
}

enum class Zone { EAST; init { Events.items += "zone" } }
enum class Service { FAST; init { Events.items += "service" } }
enum class Label { GIFT; init { Events.items += "label" } }

annotation class Carrier(val mode: Service, val zone: Zone = Zone.EAST)
annotation class Crate(val count: Int = 2, val labels: Array<Label> = [Label.GIFT])

fun manifest(rule: Carrier) = "${rule.mode}:${rule.zone}"
fun packing(crate: Crate) = "${crate.count}:${crate.labels.toList()}"
