package cases

import numbers.NarrowChild
import kotlin.reflect.KFunction
import kotlin.reflect.full.memberFunctions

fun compareNumberBounds() {
    compareSuppliedNumbers()
    // The projected parameter is Int, but the inherited default stub takes java.lang.Integer.
    val child = NarrowChild()
    val fn = NarrowChild::class.memberFunctions.single { it.name == "defaulted" }
    fun invoke(value: Any?) = fn.callBy(mapOf(fn.parameters.first() to child, fn.parameters.last() to value))
    val failure = runCatching { invoke(1.toShort()) }.exceptionOrNull()
    check(failure is IllegalArgumentException && child.defaults == 0)
    check(invoke(null) == (1 to null))
    check(invoke(2) == (2 to 2))
    println("case number-default ${child.defaults}")
}

private fun compareSuppliedNumbers() = numbers.compareNumberBounds<KFunction<*>>(
    "case",
    { it.kotlin.constructors.single() },
    { type, name -> type.kotlin.memberFunctions.single { it.name == name } },
) { fn, named, args ->
    if (named) fn.callBy(fn.parameters.zip(args).toMap()) else fn.call(*args)
}
