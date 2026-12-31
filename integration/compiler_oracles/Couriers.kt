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

@Suppress("PARAMETER_NAME_CHANGED_ON_OVERRIDE")
interface Partner<T> : Dispatch<T> {
    override fun equals(candidate: Any?): Boolean
}

interface Broker : Partner<Int>

abstract class Supplier : Broker

class Service : Supplier() {
    override fun ship(quantity: Int) = "service$quantity"
    override fun equals(candidate: Any?) = this === candidate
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

@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.VALUE_PARAMETER)
annotation class TrackingKey

@Suppress("PARAMETER_NAME_CHANGED_ON_OVERRIDE")
interface Trace {
    override fun equals(@TrackingKey key: Any?): Boolean
}

abstract class Entry : Trace
class Receipt : Entry() {
    override fun equals(key: Any?) = this === key
    override fun hashCode() = 28
}

private fun key(owner: KClass<*>, receiver: Any): String {
    val equal = owner.members.single { it.name == "equals" }
    val (target, item) = equal.parameters
    val marked = item.annotations.any { it is TrackingKey }
    val same = equal.callBy(mapOf(item to receiver, target to receiver))
    val other = equal.call(receiver, null)
    return "${item.name}:$marked:$same/$other"
}

fun main() {
    val orders = listOf(Outgoing::class, Incoming::class).map(::runRoute)
    val partners = listOf(Partner::class, Broker::class).map(::compare)
    val plain = key(Supplier::class, Service())
    val annotated = key(Entry::class, Receipt())
    println("couriers|$orders|$entries|$partners|$plain|$annotated")
}
