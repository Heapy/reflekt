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
    println("parents|$first|$second|$third")
}
