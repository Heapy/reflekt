package boundary

import kotlin.reflect.KProperty1
import kotlin.reflect.full.callSuspend
import kotlin.reflect.full.callSuspendBy
import kotlin.reflect.full.declaredMemberProperties
import kotlin.reflect.jvm.isAccessible

class Meter(val label: String, val low: Int, val high: Int) {
    var count: Long = 0

    fun add(value: Long) = (count + value).also { count = it }
    private suspend fun adjust(value: Long = 4) = add(value)
}

private fun readText(property: KProperty1<Meter, String>, receiver: Meter) = property.get(receiver)
private fun readNumber(property: KProperty1<Meter, Int>, receiver: Meter) = property.get(receiver)

suspend fun main() {
    val meter = Meter("test", 3, 10)
    val fields = Meter::class.declaredMemberProperties.associateBy { it.name }
    val low = readNumber(Meter::low, meter)
    val high = readNumber(Meter::high, meter)
    val unique = readText(Meter::label, meter)
    val discovered = fields.getValue("label").get(meter)
    val bound = meter::add
    val widened = bound.call(2.toByte())
    val change = Meter::class.members.single { it.name == "adjust" }
    val before = change.isAccessible
    change.isAccessible = true
    val default = change.callSuspendBy(mapOf(change.parameters.first() to meter))
    val direct = change.callSuspend(meter, 9L)
    change.isAccessible = false
    val reset = change.isAccessible
    println("handles.read|$unique|$discovered|$low:$high|$widened|$before:$reset|$default:$direct|${meter.count}")
}
