@file:OptIn(ExperimentalContextParameters::class)

package boundary

import kotlin.reflect.*
import kotlin.reflect.full.*

open class Channels<T> {
    context(_: CharSequence, count: Int)
    fun format(prefix: String = "row") = "$prefix/$count"

    context(`$context-String`: String)
    fun literal() = `$context-String`

    context(current: T)
    fun String.appendItem(value: T = current) = "$this:$value"

    context(_: CharSequence, unit: Int)
    val weight: Int get() = unit * 2
}

class Named : Channels<String>()

fun main(args: Array<String>) {
    val oracle = args.single() == "oracle"
    val subject = Named()
    val members = Named::class.members.associateBy { it.name }
    val format = members.getValue("format")
    val names = format.parameters.map { it.name }
    // Full 2.4.21 misindexes inherited context defaults (F2). Use the language for omissions.
    val defaults = if (oracle) with("title") { with(5) { subject.format() } }
        else format.callBy(format.parameters.zip(listOf(subject, "title", 5)).toMap())
    val literal = members.getValue("literal")
    val key = literal.contextParameters.single()
    val extension = members.getValue("appendItem")
    val appended = if (oracle) with(subject) { with("end") { "start".appendItem() } }
        else extension.callBy(extension.parameters.zip(listOf(subject, "end", "start")).toMap())
    val weight = members.getValue("weight")
    val contexts = weight.contextParameters.map { it.name }
    val getter = (weight as KProperty<*>).getter
    val slots = extension.parameters.map { it.kind }
    println("context.slots|$names|$defaults|${key.name}:${literal.call(subject, "k")}|$slots|$appended|" +
        "$contexts|${getter.contextParameters.map { it.name }}|${getter.call(subject, "tag", 9)}")
}
