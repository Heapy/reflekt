package frozen

import kotlin.reflect.KMutableProperty
import kotlin.reflect.full.declaredMemberProperties

@Target(AnnotationTarget.VALUE_PARAMETER)
annotation class FieldLabel

class FieldSlots {
    @JvmField var exposed = 1
    var limited = 2
        private set
    private var secret = 3
    var ordinary = 4
    @setparam:FieldLabel var marked = 5
    @setparam:FieldLabel var custom = 6
        private set(input) { field = input }
}

fun main(args: Array<String>) {
    val slots = FieldSlots::class.declaredMemberProperties.associateBy { it.name }
    val expected = mapOf("exposed" to null, "limited" to "value", "secret" to null,
        "ordinary" to null, "marked" to "value", "custom" to "input")
    for ((name, parameter) in expected) {
        val setter = (slots.getValue(name) as KMutableProperty<*>).setter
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
