package frozen

import kotlin.reflect.*

open class RelayParent<T> {
    fun scalar(value: T?) = value
    fun generic(value: Array<T?>) = value
    fun concrete(value: Array<Number?>) = value
}

class SuppliedNumbers : LocalBounded<Number>()
class ErasedNumbers : LocalBounded.Erased()

private fun KType.elementName(array: Boolean): String {
    val type = if (array) {
        val element = arguments.single()
        check(element.variance == KVariance.INVARIANT)
        checkNotNull(element.type)
    } else this
    return (type.classifier as KClass<*>).simpleName + if (type.isMarkedNullable) "?" else ""
}

fun main(args: Array<String>) {
    val erased = ErasedNumbers()
    val values = arrayOfNulls<Number>(1)
    check(erased.generic(values) === values)
    for (receiver in listOf(SuppliedNumbers(), erased)) {
        val methods = receiver::class.members.associateBy { it.name }
        val shapes = listOf("scalar", "generic", "concrete").map { name ->
            val method = methods.getValue(name)
            val (target, input) = method.parameters
            val array = name != "scalar"
            val shape = method.returnType.elementName(array)
            check(input.type.elementName(array) == shape)
            val value = if (array) values else null
            check(method.call(receiver, value) === value)
            check(method.callBy(mapOf(input to value, target to receiver)) === value)
            shape
        }
        println("${receiver::class.simpleName} $shapes")
        val expected = when {
            receiver !== erased -> List(3) { "Number?" }
            args.single() == "2.4.21-oracle" -> listOf("Number?", "Number", "Number?")
            args.single() == "2.5.0-oracle" -> listOf("Number?", "Any?", "Any?")
            else -> List(3) { "Number?" }
        }
        check(shapes == expected) { "Expected $expected, got $shapes" }
    }
}
