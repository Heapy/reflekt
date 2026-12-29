package frozen

import external.ArrayParent
import kotlin.reflect.KCallable

class Ordered : ArrayParent<String>()

private fun signature(method: KCallable<*>): String {
    val variable = method.typeParameters.single()
    val bound = variable.upperBounds.single()
    val argument = bound.arguments.single()
    val input = method.parameters[1].type
    return "${bound.classifier == Comparable::class}:${argument.variance}:" +
        "${argument.type?.classifier == variable}:${input.classifier == variable}"
}

fun main() {
    val owner: Any = Ordered()
    val methods = owner::class.members.associateBy { it.name }
    val bounds = listOf("bounded", "probe").map { signature(methods.getValue(it)) }
    val method = methods.getValue("bounded")
    val value = method.call(owner, "book")
    val identity = method.returnType.classifier == method.typeParameters.single()
    println("java.bounds|$bounds|$identity|$value")
}
