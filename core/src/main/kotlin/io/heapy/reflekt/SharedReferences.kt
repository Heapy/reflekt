package io.heapy.reflekt

import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.jvm.internal.PropertyReference1Impl
import kotlin.reflect.KClass
import kotlin.reflect.KFunction
import kotlin.reflect.KProperty1

// One implementation per arity. The generated lambda has the same typed arguments as a Kotlin
// reference, so direct invocation does not have to allocate an array for the argument binder.
private class FunctionZero(
    override val declaringClass: Class<*>, name: String, signature: String, private val body: () -> Any?,
) : FunctionReferenceImpl(0, declaringClass, name, signature, 0), DeclaredReference, () -> Any? {
    override fun invoke() = body()
}

private class FunctionOne(
    override val declaringClass: Class<*>, name: String, signature: String, private val body: (Any?) -> Any?,
) : FunctionReferenceImpl(1, declaringClass, name, signature, 0), DeclaredReference, (Any?) -> Any? {
    override fun invoke(first: Any?) = body(first)
}

private class FunctionTwo(
    override val declaringClass: Class<*>, name: String, signature: String, private val body: (Any?, Any?) -> Any?,
) : FunctionReferenceImpl(2, declaringClass, name, signature, 0), DeclaredReference, (Any?, Any?) -> Any? {
    override fun invoke(first: Any?, second: Any?) = body(first, second)
}

private class ReadOnlyProperty(
    override val declaringClass: Class<*>, name: String, signature: String, private val read: (Any?) -> Any?,
) : PropertyReference1Impl(declaringClass, name, signature, 0), DeclaredReference {
    override fun get(receiver: Any?) = read(receiver)
}

@Suppress("UNCHECKED_CAST")
public fun sharedFunction(type: KClass<*>, name: String, signature: String, body: Function<*>): KFunction<*> =
    when (body) {
        is Function0<*> -> FunctionZero(type.java, name, signature, body)
        is Function1<*, *> -> FunctionOne(type.java, name, signature, body as (Any?) -> Any?)
        is Function2<*, *, *> -> FunctionTwo(type.java, name, signature, body as (Any?, Any?) -> Any?)
        else -> error("Unsupported function arity for $signature")
    }

@Suppress("UNCHECKED_CAST")
public fun sharedProperty(type: KClass<*>, name: String, signature: String, read: Function1<*, *>): KProperty1<*, *> =
    ReadOnlyProperty(type.java, name, signature, read as (Any?) -> Any?)
