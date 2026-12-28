package boundary

import kotlin.collections.single as standardSingle
import kotlin.reflect.KCallable
import kotlin.reflect.KClass
import kotlin.reflect.full.declaredMemberFunctions

open class Base {
    fun left() = 1
}

class Router : Base() {
    fun right() = 2
}

private var lookups = 0

private fun <T> Iterable<T>.single(predicate: (T) -> Boolean): T {
    lookups++
    return first(predicate)
}

private val KCallable<*>.alias: String get() = when (name) {
    "left" -> "right"
    "right" -> "left"
    else -> name
}

private fun String.means(route: String): Boolean = this == "left" && route == "right"

private fun escaped(type: KClass<*>): Boolean {
    var completed = false
    run {
        type.members.standardSingle { return@run it.name == "right" }
        completed = true
        false
    }
    return !completed
}

private fun missing(block: () -> KCallable<*>) = try {
    block().name
} catch (_: NoSuchElementException) {
    "no match"
}

private fun resolve(type: KClass<*>) {
    val custom = type.members.single { it.name == "left" }
    val alias = type.members.standardSingle { it.alias == "right" }
    val translated = type.members.standardSingle { it.name.means("right") }
    val declared = type.declaredMemberFunctions.standardSingle()
    val missingMethod = missing {
        type.declaredMemberFunctions.standardSingle { candidate: KCallable<*> -> candidate.name == "left" }
    }
    val missingCtor = missing { type.constructors.standardSingle { it.parameters.isNotEmpty() } }
    val reference = type.members.standardSingle { "right" == it.name }
    val captured = missing { type.members.standardSingle { reference.name == "left" } }
    println("routes.alias|${custom.name}/$lookups|${alias.name}|${translated.name}|${declared.name}|" +
        "${escaped(type)}|$missingMethod|$missingCtor|$captured")
}

fun main() = resolve(Router::class)
