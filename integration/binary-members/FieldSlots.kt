package frozen

import kotlin.reflect.KMutableProperty
import kotlin.reflect.full.declaredMemberProperties

@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY,
    AnnotationTarget.PROPERTY_GETTER, AnnotationTarget.PROPERTY_SETTER)
annotation class FieldLabel

class FieldSlots {
    @JvmField @FieldLabel @get:FieldLabel @set:FieldLabel var exposed = 1
    @FieldLabel @get:FieldLabel @set:FieldLabel var limited = 2
        private set
    @FieldLabel @get:FieldLabel @set:FieldLabel private var secret = 3
    @FieldLabel @get:FieldLabel @set:FieldLabel var ordinary = 4
    @setparam:FieldLabel var marked = 5
    @setparam:FieldLabel var custom = 6
        private set(input) { field = input }
}

fun main(args: Array<String>) {
    val slots = FieldSlots::class.declaredMemberProperties.associateBy { it.name }
    val expected = mapOf("exposed" to null, "limited" to "value", "secret" to null,
        "ordinary" to null, "marked" to "value", "custom" to "input")
    for ((name, parameter) in expected) {
        val property = slots.getValue(name) as KMutableProperty<*>
        val setter = property.setter
        if (name != "marked" && name != "custom") {
            check(property.annotations.single() is FieldLabel)
            check(property.getter.annotations.any { it is FieldLabel } == (name == "limited" || name == "ordinary"))
            check(setter.annotations.any { it is FieldLabel } == (name == "ordinary"))
        }
        val input = setter.parameters.last()
        check(input.name == parameter) { "$name: ${input.name}" }
        val labels = runCatching { input.annotations.filterIsInstance<FieldLabel>().size }
        if (name == "limited" && args.single() == "2.5.0-oracle") {
            val error = checkNotNull(labels.exceptionOrNull())
            check(error.javaClass.simpleName == "KotlinReflectionInternalError")
            check("Unsupported parameter owner" in error.message.orEmpty())
        } else {
            check(labels.getOrThrow() == if (name == "marked" || name == "custom") 1 else 0)
        }
    }
    println("field parameters " + args.single())
}
