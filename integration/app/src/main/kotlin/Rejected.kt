package demo

import io.heapy.reflekt.Reflekt
import kotlin.reflect.KClass
import kotlin.reflect.full.memberExtensionProperties
import java.lang.reflect.InvocationTargetException

class ReifiedProperty {
    inline val <reified T> T.matchesText: Boolean get() = "x" is T
}

abstract class AbstractService public constructor()
open class OpenService
class ChildService : OpenService()

fun rejectedCalls(type: KClass<ReifiedProperty>, full: Boolean) {
    external.checkMetaAnnotations()
    val incompatible = runCatching { Reflekt.constructor<OpenService, () -> ChildService>() }
    check(incompatible.exceptionOrNull() is IllegalArgumentException) { "Incorrect return type $incompatible" }
    val factory = runCatching { Reflekt.constructor<AbstractService, () -> AbstractService>() }
    check(factory.exceptionOrNull() is IllegalArgumentException) { "Abstract factory $factory" }

    val target = ReifiedProperty()
    fun verify(call: () -> Any?) {
        val result = runCatching(call)
        val error = result.exceptionOrNull()
        if (full) {
            check(error is InvocationTargetException && error.cause is UnsupportedOperationException) { result }
        } else {
            check(error is UnsupportedOperationException && error.message.orEmpty().contains("fallback.set(true)")) { result }
        }
    }
    verify { ReifiedProperty::class.memberExtensionProperties.single().call(target, 1) }
    verify { type.memberExtensionProperties.single().call(target, 1) }
}
