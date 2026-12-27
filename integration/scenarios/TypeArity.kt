package cases

import kotlin.reflect.*
import kotlin.reflect.full.*

class TypeOuter<A, B> {
    inner class Child<C>
    class Nested<C>
}

fun typeContracts() {
    val types = listOf<KClass<*>>(
        Array<String>::class, Array<Any>::class, Array<Array<String>>::class, Array<IntArray>::class,
        Array<Int>::class, Array<Number>::class, IntArray::class, Array<CharSequence>::class,
        String::class, Any::class, Cloneable::class, java.io.Serializable::class, List::class, Map::class,
        Map.Entry::class, TypeOuter.Child::class, TypeOuter.Nested::class, java.util.AbstractMap.SimpleEntry::class,
    )
    for ((i, type) in types.withIndex()) {
        val arity = (0..4).map { count ->
            runCatching { type.createType(List(count) { KTypeProjection.STAR }, nullable = true) }
                .fold({ "${it.arguments.size}/${it.isMarkedNullable}" }, { it.javaClass.simpleName })
        }
        println("case arity $i $arity")
        val bases = types.withIndex().filter { (_, base) -> type.isSubclassOf(base) }.map { it.index }
        val supers = types.withIndex().filter { (_, base) -> base.isSuperclassOf(type) }.map { it.index }
        println("case arrays $i $bases $supers")
    }
}
