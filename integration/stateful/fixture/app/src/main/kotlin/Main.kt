package app

import api.Mark
import io.heapy.reflekt.Reflekt
import kotlin.reflect.KClass
import kotlin.reflect.full.primaryConstructor

private fun describe(type: KClass<*>): String {
    val tag = type.annotations.filterIsInstance<Mark>().singleOrNull()?.label
    val parent = type.supertypes.single { it.arguments.isNotEmpty() }
    val generic = parent.arguments.single().type!!
    val instance = type.primaryConstructor!!.callBy(emptyMap())
    val method = type.members.single { it.name == "render" }
    val result = method.callBy(mapOf(method.parameters.first() to instance))
    return listOf(type.qualifiedName, type.visibility, tag, (parent.classifier as KClass<*>).simpleName,
        (generic.classifier as KClass<*>).simpleName, generic.isMarkedNullable, result).joinToString("/")
}

fun main(args: Array<String>) {
    fun state(line: String) = println("STATE[${args.single()}] $line")
    state("model=" + construct() + " library=" + library())
    state("external=" + external() + " indexed=" + (Reflekt.findClass("external.Extension") != null))
    val routes = Reflekt.types().filter { it.qualifiedName?.startsWith("routes.") == true }
    state("routes=" + routes.map(::describe).sorted())
}
