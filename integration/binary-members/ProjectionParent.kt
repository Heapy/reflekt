@file:Suppress("REDUNDANT_PROJECTION", "PLATFORM_CLASS_MAPPED_TO_KOTLIN")

package shared

class ProjectionBox<out T>

open class ProjectionParent<T> {
    fun edited(input: List<out T>) = input
    fun platform(input: java.util.List<out T>) = input
    fun mutable(input: MutableList<out T>) = input
    fun nested(input: Map<out T, out List<out T>>) = input
    fun lower(input: Comparable<in T>) = input
    fun custom(input: ProjectionBox<out T>) = input
    fun arrays(input: List<out Array<out T>>) = input
    fun echo(input: T) = input
    fun <U : T> limit(input: U) = input
}
