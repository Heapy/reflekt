package frozen

import external.JavaBounds
import kotlin.reflect.KClass
import kotlin.reflect.KTypeParameter

open class JavaBoundChild : JavaBounds<String>()
class JavaBoundRelay : JavaBoundChild()

open class KotlinBounds<T> {
    fun <R : T> same(item: R) = item
    fun <R : List<T>> many(item: R) = item
    fun <R : Comparable<T>> compare(item: R) = item
    fun <R : Comparable<R>> recursive(item: R) = item
    fun plain(item: T) = item
}
class KotlinBoundChild : KotlinBounds<String>()

fun main(args: Array<String>) {
    for (owner in listOf(JavaBoundChild::class, JavaBoundRelay::class, KotlinBoundChild::class)) {
        val members = owner.members.associateBy { it.name }
        check(members.getValue("plain").returnType.classifier == String::class)
        val results = listOf("same", "many", "compare", "recursive").map {
            val parameter = members.getValue(it).typeParameters.single()
            val bound = parameter.upperBounds.single()
            when (val type = (bound.arguments.singleOrNull()?.type ?: bound).classifier) {
                parameter -> "self"
                is KClass<*> -> type.simpleName
                is KTypeParameter -> type.name
                else -> error("Unknown bound $bound")
            }
        }
        println("${owner.simpleName} $results")
        if (args.isEmpty()) continue
        // F22. Full 2.5 leaves T in Java method bounds even when plain(T) returns String.
        val expected = if (args.single() == "2.5.0-oracle" && owner != KotlinBoundChild::class) "T" else "String"
        check(results == listOf(expected, expected, expected, "self"))
    }
}
