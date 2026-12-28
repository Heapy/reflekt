package joint

import foreign.Foreign
import foreign.localEntry
import io.heapy.reflekt.portable.catalogOf
import kotlin.reflect.KClass
import kotlin.reflect.full.primaryConstructor

class Item(val number: Int = 8) {
    class Nested
}

private fun item(type: KClass<Item>) = type.primaryConstructor!!.callBy(emptyMap())

fun main() {
    check(catalogOf(Item::class)["joint.Item"]?.type == Item::class)
    check(catalogOf(Item.Nested::class)["joint.Item.Nested"]?.type == Item.Nested::class)
    class Local
    check(catalogOf(Item::class).subtypesOf(Local::class).isEmpty())
    val foreign = catalogOf(Foreign::class)
    val entry = foreign.annotatedWith(Foreign.marker().kotlin).single()
    check(entry.type == Foreign::class && Foreign.base().kotlin in entry.ancestors)
    check(localEntry().annotations == entry.annotations)
    check(catalogOf(Foreign::class).annotatedWith(Deprecated::class).isEmpty())
    check(item(Item::class).number == 8)
    println("Joint JVM plugins OK")
}
