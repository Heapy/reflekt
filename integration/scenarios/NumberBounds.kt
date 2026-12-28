package cases

import kotlin.reflect.KFunction
import kotlin.reflect.full.memberFunctions

fun compareNumberBounds() = numbers.compareNumberBounds<KFunction<*>>(
    "case",
    { it.kotlin.constructors.single() },
    { type, name -> type.kotlin.memberFunctions.single { it.name == name } },
) { fn, named, args ->
    if (named) fn.callBy(fn.parameters.zip(args).toMap()) else fn.call(*args)
}
