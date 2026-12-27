package cases

import kotlin.reflect.KClass
import kotlin.reflect.KFunction2
import kotlin.reflect.KTypeParameter
import kotlin.reflect.full.declaredMemberFunctions

class Containers {
    fun <T> items(item: T): List<T> = listOf(item)
    fun <T> unique(value: List<T>): Set<T> = value.toSet()
    fun <T : Any> reversed(entry: Map<T, String>): Map<String, T> =
        entry.entries.associate { it.value to it.key }
    fun <T : CharSequence> constrained(value: T): List<T> = listOf(value)
    fun <T> nullable(value: T?): T? = value
    fun <T> defaulted(value: T? = null): List<T?> = listOf(value)
    fun <T> array(value: Array<T>): List<T> = value.toList()
}

fun compareContainerTypes(owner: KClass<Containers>) {
    val subject = Containers()
    val members = owner.declaredMemberFunctions.associateBy { it.name }
    val expected: KFunction2<Containers, String, List<String>> = Containers::items
    val items = members.getValue("items")
    val type = items.returnType.arguments.single().type!!.classifier as KTypeParameter
    val keys = items.parameters
    println("case container types " + listOf(
        type.name, type == items.typeParameters.single(), keys[1].type.classifier == type,
        items.call(subject, null), items.callBy(mapOf(keys[0] to subject, keys[1] to "a")),
        items == expected, expected == items, items.hashCode() == expected.hashCode(),
    ))
    val defaulted = members.getValue("defaulted")
    val invalid = runCatching { members.getValue("constrained").call(subject, 11) }.exceptionOrNull()
    println("case container calls " + listOf(
        members.getValue("unique").call(subject, listOf(2, 1, 2)),
        members.getValue("reversed").call(subject, mapOf(1 to "a")),
        members.getValue("nullable").call(subject, null),
        members.getValue("array").call(subject, arrayOf(1, 2)),
        defaulted.callBy(mapOf(defaulted.parameters.first() to subject)),
        invalid?.javaClass?.simpleName, invalid?.cause?.javaClass?.simpleName,
    ))
}
