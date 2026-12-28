package boundary

import io.heapy.reflekt.Reflekt
import kotlin.reflect.KClass
import kotlin.reflect.full.companionObject
import kotlin.reflect.full.memberProperties

annotation class Flag(val label: String)
interface Parent

@Flag("written")
class Child(val code: Int = 33) : Parent {
    companion object Named
    class Nested
}

fun main(args: Array<String>) {
    val labels = Child::class.annotations.filterIsInstance<Flag>().map { it.label }
    val parents = Child::class.supertypes.map { it.classifier }.filterIsInstance<KClass<*>>()
    val nested = Child::class.nestedClasses.mapNotNull { it.simpleName }.sorted()
    val companion = Child::class.companionObject?.simpleName
    val fields = Child::class.memberProperties.map { it.name }
    val observed = Child::class.constructors.single().call(8).code
    val factory: (Int) -> Child = if (args.single() == "oracle") ::Child else Reflekt.constructor<Child, (Int) -> Child>()
    println("index.related|$labels|${Parent::class in parents}|$nested|$companion|$fields|$observed|${factory(4).code}")
}
