package frozen

import excluded.outsideHidden
import kotlin.reflect.*
import kotlin.reflect.full.*

open class MethodChild : raw.MethodParent() { fun local() = 1 }
class MethodLeaf : MethodChild()
class PropertyChild : raw.PropertyParent() { val local = 2 }
class PublicChild : raw.PublicParent()

private fun declared(type: KClass<*>) = type.declaredMembers.map { it.name }
private fun methods(type: KClass<*>) = type.memberFunctions

private fun verify(missing: Boolean, receiver: Any, expected: Int, read: () -> Collection<KCallable<*>>) {
    if (missing) {
        val error = runCatching { read() }.exceptionOrNull()
        check(error is UnsupportedOperationException && "Index the declaration" in error.message.orEmpty()) {
            "Expected an incomplete table for ${receiver::class}, got $error"
        }
        return
    }
    val member = read().single { it.name == "hidden" && it.visibility == KVisibility.INTERNAL }
    check(member.call(receiver) == expected)
}

fun checkInternal(minimal: Boolean, indexed: Boolean) {
    val missing = minimal && !indexed
    check(PublicChild::class.memberProperties.single().visibility == KVisibility.PUBLIC)
    check(declared(MethodChild::class) == listOf("local"))
    check(declared(PropertyChild::class) == listOf("local"))
    check(MethodLeaf::class.memberProperties.single().name == "visible")
    check(PropertyChild::class.memberFunctions.any { it.name == "visible" })
    verify(missing, MethodChild(), 7) { MethodChild::class.members }
    verify(missing, MethodLeaf(), 7) { methods(MethodLeaf::class) }
    verify(missing, PropertyChild(), 9) { PropertyChild::class.memberProperties }
    // The excluded child has no table to link, even when the parent provider is present.
    val failure = runCatching { outsideHidden() }.exceptionOrNull()
    check(if (minimal) failure is UnsupportedOperationException else failure is IllegalArgumentException) {
        "A hidden overload can make single ambiguous, got $failure"
    }
}
