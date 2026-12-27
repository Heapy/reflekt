package injected

import kotlin.reflect.KClass

fun inspect(type: KClass<*>) = type.members.size
