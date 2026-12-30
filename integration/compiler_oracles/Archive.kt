package boundary

import kotlin.reflect.KClass
import kotlin.reflect.KType

open class Archive<T> {
    fun <U : T> copy(rows: Array<U>) = rows
    fun <U : T> nested(rows: Array<Array<out U>>) = rows
}

class Names : Archive<Array<String>>()
class Weights : Archive<Array<Array<Int>>>()

private fun KType.jvmName() = (this.classifier as KClass<*>).java.name

private fun inspect(type: KClass<*>, name: String): String {
    val method = type.members.single { it.name == name }
    val local = method.typeParameters.single()
    val bound = local.upperBounds.single()
    val parameter = method.parameters.last().type
    val result = method.returnType
    val element = parameter.arguments.single().type!!
    val variable = if (name == "copy") element else element.arguments.single().type!!
    return "${bound.jvmName()}:${parameter.jvmName()}:${result.jvmName()}:${variable.classifier == local}"
}

fun main() {
    val names = listOf("copy", "nested").map { inspect(Names::class, it) }
    val weights = listOf("copy", "nested").map { inspect(Weights::class, it) }
    println("archive|$names|$weights")
}
