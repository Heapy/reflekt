package lite

import kotlinx.reflect.lite.KCallable
import kotlinx.reflect.lite.jvm.kotlin as asLite

fun compareLiteNumberBounds() = numbers.compareNumberBounds<KCallable<*>>(
    "lite",
    { it.asLite.constructors.single() },
    { type, name -> type.asLite.members.single { it.name == name } },
) { fn, named, args ->
    if (named) fn.callBy(fn.parameters.zip(args).toMap()) else fn.call(*args)
}
