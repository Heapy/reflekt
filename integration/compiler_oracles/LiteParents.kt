package boundary

import kotlinx.reflect.lite.KClass
import kotlinx.reflect.lite.jvm.kotlin

interface Named
interface Tagged
class Implicit : Named, Tagged
class Explicit : Tagged, Named, Any()
open class Base
data class Extended(val id: Int) : Base(), Named

private fun parents(type: KClass<*>): String {
    val names = type.supertypes.map { (it.classifier as? KClass<*>)?.simpleName }
    return "$names:${type.isData}"
}

fun main() {
    val first = parents(Implicit::class.java.kotlin)
    val second = parents(Explicit::class.java.kotlin)
    val third = parents(Extended::class.java.kotlin)
    val base = quote(Tariff::class.java.kotlin, Tariff())
    val own = quote(Retail::class.java.kotlin, Retail())
    val inherited = quote(Branch::class.java.kotlin, Branch())
    println("parents|$first|$second|$third|$base|$own|$inherited")
}

open class Tariff {
    open fun charge(count: Int = 4) = count + 1
}

class Retail : Tariff() {
    override fun charge(count: Int) = count * 2
}

class Branch : Tariff()

private fun quote(owner: KClass<*>, receiver: Tariff): String {
    val charge = owner.members.single { it.name == "charge" }
    val (target, units) = charge.parameters
    val price = charge.callBy(mapOf(units to 7, target to receiver))
    val optional = units.isOptional
    val args = if (optional) mapOf(target to receiver) else mapOf(target to receiver, units to 3)
    val selected = charge.callBy(args)
    val result = "${units.name}/$optional/$price/$selected"
    if (receiver !is Retail) return result
    val missing = try {
        charge.callBy(mapOf(target to receiver))
    } catch (_: IllegalArgumentException) {
        "required"
    }
    return "$result/$missing"
}
