package boundary

import kotlin.reflect.full.*

private annotation class LocalTag

// The first parent delegates properties. Its own private method must not poison its children.
open class Fields { @get:LocalTag val id = 1 }
open class Actions : Fields() {
    @LocalTag fun run() = 0
    private inline fun <reified T> probe(value: Any) = value is T
}
open class MethodRelay : Actions() {
    private inline fun <reified T> check(value: Any) = value is T
}
@LocalTag class DirectMethods : Actions()
abstract class RelayedMethods : MethodRelay()

// Reverse the two groups. A relay needs a complete declared group to merge inherited properties.
open class Methods { @LocalTag fun route() = 0 }
open class Data : Methods() {
    @get:LocalTag val key = 1
    private val String.extra get() = 0
}
open class PropertyRelay : Data() {
    private val String.suffix get() = 1
}
class DirectProperties : Data()
class RelayedProperties : PropertyRelay()

fun main() {
    val methods = listOf(
        RelayedMethods::class.declaredMemberFunctions.size,
        DirectMethods::class.memberFunctions.size,
        RelayedMethods::class.memberFunctions.size,
    )
    val properties = listOf(
        RelayedProperties::class.declaredMemberProperties.size,
        DirectProperties::class.memberProperties.size,
        RelayedProperties::class.memberProperties.size,
    )
    val constructors = RelayedMethods::class.constructors.size
    val tagged = DirectMethods::class.annotations.single() is LocalTag
    println("source.parent-rows|$methods|$properties|$constructors|$tagged")
}
