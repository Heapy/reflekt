// JVM_TARGET: 17
// IGNORE_DEXING

import org.jetbrains.reflekt.Reflekt

class WithDefault(val value: String = "OK")
class Required(val value: String)

fun box(): String {
    val factory = Reflekt.constructor<Required, (String) -> Required>()
    return factory(Reflekt.createInstance<WithDefault>().value).value
}
