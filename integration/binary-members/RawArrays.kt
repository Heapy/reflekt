package frozen

import external.RawParent
import kotlin.reflect.*

class ErasedArrays : RawParent.Erased()
class GenericArrays : RawParent.GenericRaw<String>()
class IndirectArrays : RawParent.Indirect()
class SourceArrays : LocalRaw()
class SourceObjects : LocalRaw.Explicit()
class ExplicitArrays : RawParent.Explicit()
class StringArrays : RawParent<String>()
class SuppliedSeries : RawParent.Supplied()

private fun KType.isStar() = arguments.single() == KTypeProjection.STAR

private fun checkSeries(type: KType, star: Boolean) {
    check(type.classifier == RawParent.Series::class)
    if (star) check(type.isStar()) else {
        val bound = checkNotNull(type.arguments.single().type)
        check(bound.classifier == Comparable::class && bound.isStar())
    }
}

private fun checkBounds(methods: Map<String, KCallable<*>>, legacy: Boolean, erased: Boolean, full25: Boolean) {
    checkSeries(methods.getValue("series").returnType, legacy)
    val array = methods.getValue("seriesArray")
    for (type in listOf(array.returnType, array.parameters.last().type)) {
        if (erased && full25) check(type.component() == "Any?")
        else checkSeries(checkNotNull(type.arguments.single().type), legacy && !erased)
    }
    val (first, second) = methods.getValue("pair").returnType.arguments.map { checkNotNull(it.type) }
    check(first.classifier == List::class && first.isStar())
    check(second.classifier == Map::class && second.arguments.last() == KTypeProjection.STAR)
    if (legacy) check(second.arguments.first().type == first)
    else check(second.arguments.first() == KTypeProjection.STAR)
}

private fun KType.component(): String {
    val argument = arguments.single()
    check(argument.variance == KVariance.INVARIANT)
    val element = checkNotNull(argument.type)
    val name = when (val type = element.classifier) {
        is KClass<*> -> type.simpleName
        is KTypeParameter -> type.name
        else -> error("Missing component of $this")
    }
    return name + if (element.isMarkedNullable) "?" else ""
}

fun main(args: Array<String>) {
    val target = RawParent::class.java.getMethod("texts", Array<String>::class.java)
    check(target.returnType.componentType == String::class.java)
    val legacy = args.single().startsWith("2.4.21-")
    val full25 = args.single() == "2.5.0-oracle"
    val echo = SuppliedSeries::class.members.single { it.name == "echo" }
    checkSeries(echo.returnType, legacy)
    checkSeries(echo.parameters.last().type, legacy)
    val raw = listOf(ErasedArrays(), GenericArrays(), IndirectArrays(), SourceArrays())
    for (receiver in raw + listOf(ExplicitArrays(), StringArrays(), SourceObjects())) {
        val members = receiver::class.members.associateBy { it.name }
        val shapes = listOf("texts", "numbers", "items").map { name ->
            val method = members.getValue(name)
            val parameter = method.parameters.last()
            val shape = method.returnType.component()
            check(parameter.type.component() == shape)
            val value = when (name) {
                "texts" -> arrayOf("ok")
                "numbers" -> arrayOf<Number>(1)
                else -> arrayOf<Any>(1)
            }
            check(method.call(receiver, value) === value)
            check(method.callBy(mapOf(method.parameters.first() to receiver, parameter to value)) === value)
            shape
        }
        println("${receiver::class.simpleName} $shapes")
        checkBounds(members, legacy, receiver in raw, full25)
        // F23. Full 2.5 erases even a concrete String[] on the raw parent.
        val expected = when (receiver) {
            is ExplicitArrays, is SourceObjects -> listOf("String", "N", "Any")
            is StringArrays -> listOf("String", "N", "String")
            else -> if (full25) List(3) { "Any?" } else listOf("String", "Number", "Any")
        }
        check(shapes == expected) { "Expected $expected, got $shapes" }
    }
}
