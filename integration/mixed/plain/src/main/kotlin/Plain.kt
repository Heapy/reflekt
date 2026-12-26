package joint

import io.heapy.reflekt.portable.catalogOf
import kotlin.reflect.KClass
import kotlin.reflect.full.primaryConstructor

class Item(val number: Int = 8)

private fun item(type: KClass<Item>) = type.primaryConstructor!!.callBy(emptyMap())

fun main() {
    check(catalogOf(Item::class)["joint.Item"]?.type == Item::class)
    check(item(Item::class).number == 8)
    println("Joint JVM plugins OK")
}
