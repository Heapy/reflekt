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

fun main(args: Array<String>) {
    val observations = listOf(
        measure(Digital::class, Terminal()),
        measure(Meter::class, Terminal()),
        measure(Quantity::class, Quantity()),
    )
    // Full 2.5.0 erases the component of an omitted vararg (F15). Direct calls use the projected component.
    val direct = args.single() == "oracle" && KotlinVersion.CURRENT.toString() == "2.5.0"
    val counts = Counts()
    val labels = Labels()
    val numbers = batch(counts, arrayOf(1, 2), direct) { counts.add() to counts.add("now") }
    val names = batch(labels, arrayOf("east"), direct) { labels.add() to labels.add("now") }
    println("gauge|$observations|$numbers|$names")
}

open class Readings<T> {
    fun add(key: String = "count", vararg values: T) = describe(key, values)
}
open class Channels<T : CharSequence> {
    fun add(key: String = "label", vararg values: T) = describe(key, values)
}

class Counts : Readings<Int>()
class Labels : Channels<String>()

private fun describe(key: String, values: Array<*>) =
    "$key/${values.javaClass.componentType.simpleName}/${values.size}"

private fun batch(receiver: Any, values: Array<*>, direct: Boolean, empty: () -> Pair<String, String>): String {
    val add = receiver::class.members.single { it.name == "add" }
    val (target, key, slot) = add.parameters
    val (both, omitted) = if (direct) empty() else {
        add.callBy(mapOf(target to receiver)) to add.callBy(mapOf(key to "now", target to receiver))
    }
    val supplied = add.callBy(mapOf(slot to values, target to receiver))
    val full = add.call(receiver, "now", values)
    return "${slot.isVararg}:$both,$omitted,$supplied,$full"
}
