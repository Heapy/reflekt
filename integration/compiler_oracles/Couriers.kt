package boundary

import kotlin.reflect.KClass

interface Dispatch<T> {
    fun ship(quantity: T): String
}

abstract class Carrier<T> {
    abstract fun ship(quantity: T): String
}

abstract class Outgoing : Dispatch<Int>, Carrier<Int>()
abstract class Incoming : Carrier<Int>(), Dispatch<Int>

private val entries = mutableListOf<String>()

class Consignment : Outgoing() {
    override fun ship(quantity: Int) = "both$quantity".also { entries += it }
}

class Return : Incoming() {
    override fun ship(quantity: Int) = "back$quantity".also { entries += it }
}

class Truck<T> : Dispatch<T> {
    override fun ship(quantity: T) = "interface$quantity".also { entries += it }
}

private fun runRoute(owner: KClass<*>): String {
    val operation = owner.members.singleOrNull { it.name == "ship" } ?: return "missing"
    val parameters = operation.parameters
    val ownerType = parameters.first().type.classifier == owner
    val valueType = parameters.last().type.classifier == Int::class
    fun ship(receiver: Any, amount: Int, byName: Boolean): Any? =
        if (byName) operation.callBy(mapOf(parameters.last() to amount, parameters.first() to receiver))
        else operation.call(receiver, amount)
    val courier = if (owner == Incoming::class) Return() else Consignment()
    val accepted = listOf(ship(courier, 7, false), ship(courier, 8, true))
    val refused = listOf(false, true).map { byName ->
        try {
            ship(Truck<Int>(), 9, byName)
        } catch (_: IllegalArgumentException) {
            "rejected"
        }
    }
    return "$ownerType:$valueType:$accepted:$refused"
}

interface Partner<T> : Dispatch<T> {
    override fun equals(other: Any?): Boolean
}

interface Broker : Partner<Int>

class Service : Broker {
    override fun ship(quantity: Int) = "service$quantity"
    override fun equals(other: Any?) = this === other
    override fun hashCode() = 17
}

private fun compare(owner: KClass<*>): String {
    val operation = owner.members.single { it.name == "equals" }
    val (target, item) = operation.parameters
    val local = Service()
    val same = operation.call(local, local)
    val truck = Truck<Int>()
    val args = mapOf(item to truck, target to truck)
    val other = try {
        operation.callBy(args).toString()
    } catch (_: IllegalArgumentException) {
        "rejected"
    }
    return "$same:$other"
}

fun main() {
    val orders = listOf(Outgoing::class, Incoming::class).map(::runRoute)
    val partners = listOf(Partner::class, Broker::class).map(::compare)
    println("couriers|$orders|$entries|$partners")
}
