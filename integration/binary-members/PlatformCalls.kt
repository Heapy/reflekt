package frozen

import external.PlatformNumbers
import kotlin.reflect.*

open class Numbers<T> : PlatformNumbers<T>()
class TextNumbers : Numbers<String>()
class NullableNumbers : Numbers<Int?>()

private fun checkCall(receiver: Any, fn: KCallable<*>, input: Any?, expected: Any?, reject: Boolean = false) {
    val parameters = fn.parameters
    for (named in listOf(false, true)) {
        val result = try {
            if (named) fn.callBy(mapOf(parameters[0] to receiver, parameters[1] to input))
            else fn.call(receiver, input)
        } catch (failure: IllegalArgumentException) {
            if (reject) continue
            throw failure
        }
        check(!reject && result == expected) { "${fn.name}($input) returned $result with named=$named" }
    }
}

fun main() {
    for (owner in listOf(Numbers<String>(), TextNumbers(), NullableNumbers())) {
        val methods = owner::class.members.associateBy { it.name }
        for (name in listOf("boxed", "enhanced", "optional", "constrained")) {
            val method = methods.getValue(name)
            check(!method.parameters[1].type.isMarkedNullable && !method.returnType.isMarkedNullable)
            checkCall(owner, method, null, null)
            checkCall(owner, method, 7, 7)
            checkCall(owner, method, 7.toByte(), null, reject = true)
        }
        val primitive = methods.getValue("primitive")
        checkCall(owner, primitive, null, null, reject = true)
        checkCall(owner, primitive, 7.toByte(), 7)
        for (name in listOf("required", "loose")) {
            val method = methods.getValue(name)
            val nullable = owner is NullableNumbers
            check(method.parameters[1].type.isMarkedNullable == nullable && method.returnType.isMarkedNullable == nullable)
            checkCall(owner, method, null, null)
            checkCall(owner, method, 7.toByte(), 7.toByte())
        }
    }
}
