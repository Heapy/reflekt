package boundary

import kotlin.reflect.KMutableProperty1
import kotlin.reflect.KType
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.full.declaredMemberProperties
import kotlin.reflect.full.hasAnnotation
import kotlin.reflect.full.memberFunctions

typealias Renderer = String.(Int) -> String
typealias Ordinary = (String, Int) -> String

interface Pipeline<T> {
    fun echo(value: T): T = value
}

class Formatter(var renderer: Renderer, val ordinary: Ordinary) : Pipeline<Renderer> {
    fun apply(action: Renderer = renderer) = "x".action(2)
    fun nested(actions: Pair<*, List<Renderer?>>) = actions.second.size
    fun factory(): Renderer = renderer
    fun table(): Map<String, Renderer?> = mapOf("default" to renderer)
    fun copy(): Ordinary = ordinary
}

class PlainPipeline : Pipeline<Ordinary>

private fun KType?.role() = when {
    this == null -> "absent"
    hasAnnotation<ExtensionFunctionType>() -> "receiver"
    else -> "plain"
}

fun main() {
    val type = Formatter::class
    val constructor = type.constructors.single()
    val parameters = constructor.parameters.map { it.type.role() }
    val fields = type.declaredMemberProperties.sortedBy { it.name }.map { property ->
        val setter = if (property is KMutableProperty1<*, *>) property.setter.parameters.last().type.role() else "read-only"
        "${property.name}:${property.returnType.role()}:${property.getter.returnType.role()}:$setter"
    }
    val methods = type.declaredMemberFunctions.associateBy { it.name }
    val apply = methods.getValue("apply")
    val action = apply.parameters.last()
    val nested = methods.getValue("nested").parameters.last().type.arguments[1].type
    val inputs = listOf(action.type.role(), nested?.arguments?.singleOrNull()?.type.role())
    val outputs = methods.values.sortedBy { it.name }.map { method ->
        val result = if (method.name == "table") method.returnType.arguments[1].type else method.returnType
        "${method.name}:${result.role()}"
    }
    val parents = listOf(type, PlainPipeline::class).map { owner ->
        owner.supertypes.single { it.classifier == Pipeline::class }.arguments.single().type.role()
    }
    val echo = type.memberFunctions.single { it.name == "echo" }
    val inherited = listOf(echo.parameters.last().type.role(), echo.returnType.role())
    val renderer: Renderer = { repeat(it) }
    val ordinary: Ordinary = { name, count -> name + count }
    val result = apply.call(constructor.call(renderer, ordinary), renderer)
    println("receiver.types|$parameters|$fields|$inputs|${action.isOptional}|$outputs|$parents|$inherited|$result")
}
