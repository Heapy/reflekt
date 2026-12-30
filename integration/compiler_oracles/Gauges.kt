package boundary

import kotlin.reflect.KClass
import kotlin.reflect.KMutableProperty

interface Gauge<T> {
    var reading: T
    fun accept(input: T = reading): String
}

interface Digital : Gauge<Int>
interface Meter : Digital

private fun sample(value: Any?): String = when (value) {
    is Byte -> "byte:$value"
    is Short -> "short:$value"
    is Int -> "int:$value"
    else -> "other:$value"
}

open class Counter<T>(override var reading: T) : Gauge<T> {
    override fun accept(input: T): String {
        reading = input
        return sample(input)
    }
}
class Quantity : Counter<Int>(1)
class Terminal : Counter<Int>(2), Meter

private fun measure(type: KClass<*>, receiver: Any): String {
    val members = type.members
    val change = members.single { it.name == "accept" }
    val gauge = members.single { it.name == "reading" } as KMutableProperty<*>
    val keys = change.parameters
    val setter = gauge.setter
    val slots = setter.parameters
    val primitive = listOf(keys.last(), slots.last()).all { it.type.classifier == Int::class }
    val first = change.call(receiver, 3.toByte())
    val given = change.callBy(mapOf(keys[0] to receiver, keys[1] to 4.toShort()))
    setter.callBy(mapOf(slots[0] to receiver, slots[1] to 5.toByte()))
    val read = sample(gauge.call(receiver))
    val omitted = change.callBy(mapOf(keys.first() to receiver))
    return "$primitive:${keys.last().isOptional}:$first:$given:$read:$omitted"
}

fun main() {
    val observations = listOf(
        measure(Digital::class, Terminal()),
        measure(Meter::class, Terminal()),
        measure(Quantity::class, Quantity()),
    )
    println("gauge|$observations")
}
