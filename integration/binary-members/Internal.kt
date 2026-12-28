package frozen

import excluded.outsideHidden
import external.InternalPaths
import kotlin.reflect.*
import kotlin.reflect.full.*

open class MethodChild : raw.MethodParent() { fun local() = 1 }
class MethodLeaf : MethodChild()
class PropertyChild : raw.PropertyParent() { val local = 2 }
class PublicChild : raw.PublicParent()
class JavaMethodChild : InternalPaths.Methods()
class JavaPropertyChild : InternalPaths.Properties()
class MutableChild : InternalPaths.PublicOverride()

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

interface DefaultChoice {
    fun key() = 83
    val answer: Int get() = 84
}

open class ParentChoice : raw.CollisionParent(), DefaultChoice
class ChildChoice : ParentChoice()
class InterfaceChoice : DefaultChoice, raw.CollisionParent()
class OwnChoice : raw.CollisionParent(), DefaultChoice {
    override fun key() = 87
    override val answer: Int get() = 88
}
class JavaChoice : InternalPaths.Shadow()
class PublishedChoice : InternalPaths.Published()
open class LocalCollision { internal open fun key() = 93 }
class LocalChoice : LocalShadow()
class LocalCollisionLeaf : LocalShadow.Child()

private fun keys(receiver: Any) = methods(receiver::class).filter { it.name == "key" }
    .map { it.visibility to it.call(receiver) }.sortedBy { it.first?.name }

private fun answer(receiver: Any) = receiver::class.memberProperties.single { it.name == "answer" }
    .let { it.visibility to it.call(receiver) }

// Keep the same program and Full JAR, changing just the application's stdlib.
fun main(args: Array<String>) {
    checkShadows(args[1] == "probe", args[0].startsWith("2.5."))
    inspectPropertyOrder()
    inspectIntersections(args[1] == "oracle", args[0].startsWith("2.5."))
    for (sample in listOf(ParentChoice(), ChildChoice(), InterfaceChoice(), OwnChoice())) {
        println("method-order " + sample::class.simpleName + " " + keys(sample) + " " + answer(sample))
    }
}

private fun checkCollisions(minimal: Boolean, indexed: Boolean) {
    val split = KotlinVersion.CURRENT.isAtLeast(2, 5)
    val internal = KVisibility.INTERNAL to 81
    val modern = if (split) listOf(internal) else emptyList()
    val public = KVisibility.PUBLIC
    if (!minimal || indexed) {
        for (sample in listOf(ParentChoice(), ChildChoice(), InterfaceChoice())) {
            check(keys(sample) == modern + (public to 83)) { "Method collision for " + sample::class }
            val fromClass = split && sample !is InterfaceChoice
            check(answer(sample) == if (fromClass) KVisibility.INTERNAL to 82 else public to 84)
        }
        check(keys(OwnChoice()) == listOf(public to 87))
        check(answer(OwnChoice()) == public to 88)
        val single = runCatching { ParentChoice::class.members.single { it.name == "key" }.call(ParentChoice()) }
        check(if (split) single.exceptionOrNull() is IllegalArgumentException else single.getOrThrow() == 83)
    }
    check(keys(PublishedChoice()) == listOf(public to 92))
    check(answer(JavaChoice()) == public to 86)
    checkShadows(minimal, split)
}

private fun checkShadows(minimal: Boolean, split: Boolean) {
    val public = KVisibility.PUBLIC
    for (sample in listOf(JavaChoice(), LocalChoice(), LocalCollisionLeaf())) {
        if (minimal && split) {
            check(runCatching { keys(sample) }.exceptionOrNull() is UnsupportedOperationException) { sample::class }
        } else {
            val hidden = if (sample is JavaChoice) 81 else 93
            val shown = if (sample is JavaChoice) 85 else 94
            val inherited = if (split) listOf(KVisibility.INTERNAL to hidden) else emptyList()
            check(keys(sample) == inherited + (public to shown))
        }
    }
}

fun checkInternal(minimal: Boolean, indexed: Boolean) {
    checkCollisions(minimal, indexed)
    val missing = minimal && !indexed
    check(PublicChild::class.memberProperties.single().visibility == KVisibility.PUBLIC)
    check(declared(MethodChild::class) == listOf("local"))
    check(declared(PropertyChild::class) == listOf("local"))
    check(MethodLeaf::class.memberProperties.single().name == "visible")
    check(PropertyChild::class.memberFunctions.any { it.name == "visible" })
    verify(missing, MethodChild(), 7) { MethodChild::class.members }
    verify(missing, MethodLeaf(), 7) { methods(MethodLeaf::class) }
    verify(missing, PropertyChild(), 9) { PropertyChild::class.memberProperties }
    // A Java intermediate has no index of its own. A public Kotlin override still has usable rows.
    val sample = MutableChild()
    val exposed = MutableChild::class.memberProperties.single() as KMutableProperty<*>
    check(exposed.visibility == KVisibility.PUBLIC && exposed.setter.visibility == KVisibility.PUBLIC)
    exposed.setter.call(sample, 13)
    check(exposed.call(sample) == 13)
    verify(minimal, JavaMethodChild(), 7) { JavaMethodChild::class.memberFunctions }
    verify(minimal, JavaPropertyChild(), 9) { JavaPropertyChild::class.memberProperties }
    // The excluded child has no table to link, even when the parent provider is present.
    val failure = runCatching { outsideHidden() }.exceptionOrNull()
    check(if (minimal) failure is UnsupportedOperationException else failure is IllegalArgumentException) {
        "A hidden overload can make single ambiguous, got $failure"
    }
}
