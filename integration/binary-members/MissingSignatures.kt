package frozen

import foreign.Base
import kotlin.reflect.KClass
import kotlin.reflect.KParameter

private var calls = 0

class MissingMethod {
    fun plus(delta: Int = 7) = (++calls * 1000) + delta
    fun unrelated(): Base = Base()
}

class MissingComponent {
    fun plus(delta: Int = 7) = (++calls * 1000) + delta
    fun unrelated(): Array<Base> = emptyArray()
}

class MissingArgument {
    fun plus(delta: Int = 7) = (++calls * 1000) + delta
    fun unrelated(): List<Base> = emptyList()
}

class MissingBound {
    fun plus(delta: Int = 7) = (++calls * 1000) + delta
    fun <T : Base> unrelated(input: T) = input
}

class MissingConstructor() {
    constructor(other: Base) : this()
    fun plus(delta: Int = 7) = (++calls * 1000) + delta
}

private inline fun outcome(action: () -> Any?): String = try {
    action().toString()
} catch (failure: Throwable) {
    generateSequence(failure) { it.cause }.joinToString(" -> ") { it.javaClass.name }
}

private fun verify(owner: KClass<*>, value: Any, jvm: Boolean, absent: Boolean) {
    calls = 0
    val method = owner.members.single { it.name == "plus" }
    val (key, delta) = method.parameters
    check(key.kind == KParameter.Kind.INSTANCE && key.type.classifier == owner)
    check(delta.name == "delta" && delta.isOptional && delta.type.classifier == Int::class)
    check(method.returnType.classifier == Int::class)
    val raw = owner == MissingMethod::class || owner == MissingComponent::class
    val constructor = owner == MissingConstructor::class
    val linkage = "java.lang.NoClassDefFoundError -> java.lang.ClassNotFoundException"
    val invalid = absent && raw
    check(outcome { delta.annotations.size } == if (jvm && invalid) linkage else "0")
    check(outcome { method.call(value, 3) } == if (invalid) linkage else "1003")
    check(outcome { method.callBy(mapOf(key to value)) } == if (invalid) linkage else "2007")
    check(calls == if (invalid) 0 else 2)
    val empty = owner.constructors.single { it.parameters.isEmpty() }
    check(outcome { empty.call()::class == owner } == if (absent && constructor) linkage else "true")
    if (constructor) return
    val sibling = owner.members.single { it.name == "unrelated" }
    val expected = when {
        !absent -> "true"
        raw -> "java.lang.ClassNotFoundException"
        else -> "java.lang.TypeNotPresentException -> java.lang.ClassNotFoundException"
    }
    check(outcome { sibling.call(value) != null } == expected)
    check(outcome { sibling.callBy(mapOf(sibling.parameters.single() to value)) != null } == expected)
}

// Keep the upstream failures observable without copying them into indexed lookups.
private fun missingClassifiers(jvm: Boolean, oracle: Boolean) {
    val internalError = "kotlin.reflect.jvm.internal.KotlinReflectionInternalError"
    val result = outcome { MissingMethod::class.members.single { it.name == "unrelated" }.returnType.classifier }
    val component = outcome { MissingComponent::class.members.single { it.name == "unrelated" }.returnType.classifier }
    val bound = outcome { MissingBound::class.members.single { it.name == "plus" }.name }
    check(result == if (oracle && jvm) internalError else "null") { result }
    val array = if (jvm) internalError else "java.lang.StackOverflowError"
    check(component == if (oracle) array else "null") { component }
    check(bound == if (oracle && jvm) internalError else "plus") { bound }
    val value = MissingBound()
    val plus = MissingBound::plus
    val key = plus.parameters.first()
    val linkage = "java.lang.NoClassDefFoundError -> java.lang.ClassNotFoundException"
    check(outcome { plus.call(value, 3) } == linkage)
    check(outcome { plus.callBy(mapOf(key to value)) } == linkage)
}

fun main(args: Array<String>) {
    val jvm = args[0] == "2.5.0"
    val absent = args[1] == "absent"
    check(runCatching { Class.forName("foreign.Base") }.isFailure == absent)
    verify(MissingMethod::class, MissingMethod(), jvm, absent)
    verify(MissingComponent::class, MissingComponent(), jvm, absent)
    verify(MissingArgument::class, MissingArgument(), jvm, absent)
    verify(MissingConstructor::class, MissingConstructor(), jvm, absent)
    if (absent) missingClassifiers(jvm, args[2] == "oracle")
}
