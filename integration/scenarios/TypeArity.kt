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
    val mapped = listOf(
        String::class, Int::class, Boolean::class, Char::class, Double::class, Number::class,
        Enum::class, java.lang.Integer::class, java.lang.Void::class, java.math.BigInteger::class,
        StringBuilder::class, java.lang.invoke.MethodType::class, java.time.DayOfWeek::class,
    )
    val bases = listOf(
        java.lang.constant.Constable::class, java.lang.constant.ConstantDesc::class, java.io.Serializable::class,
        Comparable::class, Number::class, CharSequence::class, Any::class,
    )
    for (type in mapped) {
        println("case mappedBase " + type.simpleName + " " + bases.map { base -> type.isSubclassOf(base) to base.isSuperclassOf(type) })
    }
    val tokens = listOf(
        typeOf<String>(), typeOf<Int>(), typeOf<Char>(), typeOf<Float>(), typeOf<Boolean?>(),
        typeOf<Enum<*>>(), typeOf<java.time.DayOfWeek>(), typeOf<java.lang.invoke.MethodType>(),
        typeOf<java.lang.constant.ClassDesc>(), typeOf<java.lang.constant.Constable>(),
    )
    val targets = listOf(typeOf<java.lang.constant.Constable?>(), typeOf<java.lang.constant.ConstantDesc>())
    for ((i, token) in tokens.withIndex()) {
        println("case mappedToken $i " + targets.map { token.isSubtypeOf(it) to it.isSupertypeOf(token) })
    }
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
