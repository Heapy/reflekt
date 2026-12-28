package boundary

import kotlin.reflect.KMutableProperty
import kotlin.reflect.KProperty
import kotlin.reflect.full.companionObject
import kotlin.reflect.full.declaredMemberProperties

annotation class Label(val value: String = "default")

@Label("written")
class Container {
    class Nested
    companion object Named
    var description = "initial"
}

private fun shape(value: Any?): String = when (value) {
    is Collection<*> -> value.map(::shape).toString()
    is KMutableProperty<*> -> "mutable"
    is KProperty<*> -> "read-only"
    else -> "unknown"
}

fun main() {
    val nested = Container::class.nestedClasses.mapNotNull { it.simpleName }.sorted()
    val companion = Container::class.companionObject?.simpleName
    val labels = Container::class.annotations.filterIsInstance<Label>().map { it.value }
    val shape = shape(Container::class.declaredMemberProperties)
    println("literal.metadata|$nested|$companion|$labels|$shape")
}
