package perf

import kotlin.reflect.full.findAnnotation

annotation class Label(val number: Int)

@Label(456)
class Marked

internal class AnnotationLookup {
    private val type = mirror(Marked::class.java)
    fun find() = type.findAnnotation<Label>()!!.number
}
