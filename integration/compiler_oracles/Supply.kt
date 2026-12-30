package boundary

import external.Suppliers
import kotlin.reflect.KClass
import kotlin.reflect.KType

interface Stock : Suppliers.Bulk<CharSequence>, Suppliers.Select<String>
interface Reverse : Suppliers.Select<String>, Suppliers.Bulk<CharSequence>
interface Relay : Stock

private fun KType.label(): String {
    val kind = (this.classifier as? KClass<*>)?.simpleName ?: "?"
    val contents = this.arguments.singleOrNull()?.type?.let { it.label() } ?: ""
    return kind + contents + if (this.isMarkedNullable) "?" else ""
}

private fun selection(owner: KClass<*>): String {
    val methods = owner.members.filter { it.name in setOf("item", "batch", "cells", "lookup") }
    return methods.map { it.name + "=" + it.returnType.label() }.sorted().toString()
}

fun main() {
    println("supply|" + listOf(Stock::class, Reverse::class, Relay::class).joinToString("|", transform = ::selection))
}
