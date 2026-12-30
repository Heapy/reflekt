package cases

import kotlin.reflect.KMutableProperty
import kotlin.reflect.KMutableProperty0

object StaticAccessors {
    @get:JvmStatic var reader = "initial"
    @set:JvmStatic var writer = "initial"
    @get:JvmStatic @set:JvmStatic var both = "initial"
}

// Full treats a static accessor as an instance method unless @JvmStatic
// was placed on the property. Check each outcome and the resulting field.
private fun staticOutcome(call: () -> Any?): String = try {
    call().toString()
} catch (failure: IllegalArgumentException) {
    failure.javaClass.simpleName
} catch (failure: ArrayIndexOutOfBoundsException) {
    failure.javaClass.simpleName
}

private fun compareStaticAccessor(bound: KMutableProperty0<String>) {
    val owner = StaticAccessors
    val member = StaticAccessors::class.members.single { it.name == bound.name } as KMutableProperty<*>
    check(bound.get() == "initial")
    bound.set("start")
    check(bound.get() == "start")
    println("case static-accessors typed ${bound.name} ${bound.get()}")
    val reads = listOf(
        staticOutcome { bound.call() },
        staticOutcome { bound.getter.call() },
        staticOutcome { bound.callBy(emptyMap()) },
        staticOutcome { member.call(owner) },
        staticOutcome { member.getter.call(owner) },
        staticOutcome { member.callBy(mapOf(member.parameters.single() to owner)) },
    )
    fun write(call: () -> Any?): String {
        bound.set("start")
        val result = staticOutcome(call)
        return "$result/${bound.get()}"
    }
    val setter = member.setter
    val writes = listOf(
        write { bound.setter.call("next") },
        write { bound.setter.callBy(mapOf(bound.setter.parameters.single() to "next")) },
        write { setter.call(owner, "next") },
        write { setter.callBy(mapOf(setter.parameters.first() to owner, setter.parameters.last() to "next")) },
    )
    println("static-accessor ${bound.name} $reads $writes")
}

fun compareStaticAccessors() {
    compareStaticAccessor(StaticAccessors::reader)
    compareStaticAccessor(StaticAccessors::writer)
    compareStaticAccessor(StaticAccessors::both)
}
