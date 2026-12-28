package boundary

import kotlin.reflect.KClass
import kotlin.reflect.KTypeParameter
import kotlin.reflect.full.memberFunctions

class Envelope<in In : CharSequence, out Out : Number, Key : Comparable<Key>>(val head: Out) {
    fun <T : Comparable<T>> pair(
        key: In,
        matrix: Array<Array<T?>>,
        tags: List<*>,
        sink: MutableList<in T>,
        values: Map<String, T?>,
    ): Pair<Out, T?> {
        if (tags.isNotEmpty()) matrix.single().single()?.let(sink::add)
        return head to values[key.toString()]
    }

    fun bottom(): Nothing? = null
    fun boxed(): Void? = null
}

fun main() {
    val type = Envelope::class
    val parameters = type.typeParameters
    val bounds = parameters.map { "${it.name}:${it.variance}:${(it.upperBounds.single().classifier as KClass<*>).simpleName}" }
    val methods = type.memberFunctions.associateBy { it.name }
    val pair = methods.getValue("pair")
    val local = pair.typeParameters.single()
    val recursive = local.upperBounds.single().arguments.single().type?.classifier == local &&
        parameters.last().upperBounds.single().arguments.single().type?.classifier == parameters.last()
    val matrix = pair.parameters[2].type
    val nested = matrix.arguments.single().type!!.arguments.single().type!!
    val star = pair.parameters[3].type.arguments.single()
    val variance = pair.parameters[4].type.arguments.single().variance
    val result = pair.returnType.arguments.map { (it.type?.classifier as KTypeParameter).name }
    val sink = mutableListOf<Int>()
    val value = pair.call(Envelope<String, Int, Long>(7), "entry", arrayOf(arrayOf<Int?>(9)), listOf(false), sink, mapOf("entry" to 3))
    val same = methods.getValue("bottom").returnType == methods.getValue("boxed").returnType
    println("generic.tokens|$bounds|${local.name}:$recursive:${nested.classifier == local}|${nested.isMarkedNullable}:" +
        "${star.type == null && star.variance == null}:$variance|${(matrix.classifier as KClass<*>).java.name}|" +
        "${pair.parameters[1].type.classifier == parameters[0]}|$result|$value|$sink|$same")
}
