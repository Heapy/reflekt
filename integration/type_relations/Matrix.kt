package relations

import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.typeOf

// Compiled without the plugin. The index cannot infer this argument from the erased class.
private class Foreign : Comparable<Number> {
    override fun compareTo(other: Number): Int = 0
}

private class Bounded<T : Number>
private class Unknown<out T>
private class Both<A, B>

private fun partial(relation: (KType, KType) -> Boolean?) {
    fun probe(label: String, source: KType, target: KType) {
        val answer = try {
            relation(source, target).toString()
        } catch (failure: UnsupportedOperationException) {
            if (failure.message?.startsWith("No Reflekt metadata") != true ||
                failure.stackTrace.none { it.className == "io.heapy.reflekt.runtime.ClassOperationsKt" &&
                    it.methodName == "indexedIsSubtypeOf" }) throw failure
            "missing"
        }
        println("$label $answer")
    }
    probe("class", typeOf<KClass<*>>(), typeOf<KClass<out Any>>())
    probe("enum", typeOf<Enum<*>>(), typeOf<Enum<out Enum<*>>>())
    probe("star", typeOf<Bounded<*>>(), typeOf<Bounded<out Number>>())
    probe("in", typeOf<Bounded<in Int>>(), typeOf<Bounded<out Number>>())
    probe("specific", typeOf<Bounded<*>>(), typeOf<Bounded<out Int>>())
    probe("top", typeOf<Both<*, *>>(), typeOf<Both<out Any?, out Any?>>())
    probe("first", typeOf<Pair<Unknown<String>, Int>>(), typeOf<Pair<Unknown<CharSequence>, String>>())
    probe("last", typeOf<Pair<Int, Unknown<String>>>(), typeOf<Pair<String, Unknown<CharSequence>>>())
    probe("possible", typeOf<Pair<Unknown<String>, Int>>(), typeOf<Pair<Unknown<CharSequence>, Number>>())
    probe("firstVariance", typeOf<Both<Int, Int>>(), typeOf<Both<Int, out String>>())
    probe("lastVariance", typeOf<Both<Int, Int>>(), typeOf<Both<out String, Int>>())
}

fun matrix(args: Array<String>, relation: (KType, KType) -> Boolean?) {
    if (args.singleOrNull() == "partial") return partial(relation)
    if (args.singleOrNull() == "foreign") {
        println(relation(typeOf<Foreign>(), typeOf<Comparable<Number>>()))
        return
    }
    val types = tokens()
    for ((i, source) in types.withIndex()) {
        val row = StringBuilder()
        for ((j, target) in types.withIndex()) {
            try {
                row.append(if (checkNotNull(relation(source, target))) '1' else '0')
            } catch (failure: Exception) {
                throw AssertionError("Pair $i/$j ($source <: $target)", failure)
            }
        }
        println("$i $row")
    }
}
