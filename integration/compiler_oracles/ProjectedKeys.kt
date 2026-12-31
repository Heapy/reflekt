package boundary

import kotlin.reflect.KClass
import kotlin.reflect.KClassifier
import kotlin.reflect.KType
import kotlin.reflect.full.starProjectedType
import kotlin.reflect.typeOf

class Index<K : Comparable<K>, out V>
class Shelf<T> {
    inner class Label<out R>
}

private fun matches(type: KClass<*>, expected: KType): List<Boolean> {
    val key: KClassifier = type
    val known = type.starProjectedType
    val projected = key.starProjectedType
    val kinds = hashMapOf(expected to "entry")
    return listOf(
        known == expected, expected == known, projected == expected, expected == projected,
        kinds[known] == "entry", kinds[projected] == "entry",
    )
}

fun main() {
    val index = matches(Index::class, typeOf<Index<*, *>>())
    val label = matches(Shelf.Label::class, typeOf<Shelf<*>.Label<*>>())
    println("projected.keys|$index|$label")
}
