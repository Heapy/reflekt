package io.heapy.reflekt.invocation

import java.lang.invoke.MethodHandles
import java.lang.reflect.InvocationTargetException
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.jvm.internal.PropertyReference1Impl
import kotlin.reflect.KCallable
import kotlin.reflect.KClass
import kotlin.reflect.KFunction
import kotlin.reflect.KProperty1

/** A public unbound handle can remember its own declaration in the immutable installed registry. */
internal sealed class SharedFunction(
    arity: Int, override val declaringClass: Class<*>, name: String, signature: String,
) : FunctionReferenceImpl(arity, declaringClass, name, signature, 0), DeclaredReference {
    @Transient @Volatile
    var canonical: GeneratedFunction? = null
        private set

    fun link(target: GeneratedFunction) {
        if (target.reference === this) canonical = target
    }
}

// One implementation per arity. The generated lambda has the same typed arguments as a Kotlin
// reference, so direct invocation does not have to allocate an array for the argument binder.
private class FunctionZero(
    declaringClass: Class<*>, name: String, signature: String, private val body: () -> Any?,
) : SharedFunction(0, declaringClass, name, signature), () -> Any? {
    override fun invoke() = body()
}

private class FunctionOne(
    declaringClass: Class<*>, name: String, signature: String, private val body: (Any?) -> Any?,
) : SharedFunction(1, declaringClass, name, signature), (Any?) -> Any? {
    override fun invoke(first: Any?) = body(first)
}

private class FunctionTwo(
    declaringClass: Class<*>, name: String, signature: String, private val body: (Any?, Any?) -> Any?,
) : SharedFunction(2, declaringClass, name, signature), (Any?, Any?) -> Any? {
    override fun invoke(first: Any?, second: Any?) = body(first, second)
}

private class ReadOnlyProperty(
    override val declaringClass: Class<*>, name: String, signature: String, val read: (Any?) -> Any?,
) : PropertyReference1Impl(declaringClass, name, signature, 0), DeclaredReference {
    override fun get(receiver: Any?) = try {
        read(receiver)
    } catch (failure: Throwable) {
        throw sharedReadFailure(this, receiver, failure)
    }
}

// Access-controlled properties and arbitrary KProperty implementations keep their own get().
public fun sharedReader(reference: KCallable<*>): ((Any?) -> Any?)? = (reference as? ReadOnlyProperty)?.read

public fun sharedReadFailure(reference: KCallable<*>, receiver: Any?, failure: Throwable): Throwable {
    if (receiver == null) return NullPointerException()
    require((reference as ReadOnlyProperty).declaringClass.isInstance(receiver))
    return invocationFailure(failure)
}

// The Kotlin owner identifies the reference, but the JVM methods are declared by Object.
// FunctionN.invoke bypasses the reflective binder and needs its own target boundary.
internal inline fun invokeAny(receiver: Any?, call: (Any) -> Any?): Any? {
    val value = receiver ?: throw NullPointerException()
    return try { call(value) } catch (failure: Throwable) { throw invocationFailure(failure) }
}

private val art = System.getProperty("java.vm.name") == "Dalvik"

// ART can reuse a resolved new-instance instruction even after its owner's initializer threw.
// Initialize through the defining loader before that instruction can observe a failed owner.
public fun prepareConstruction(owner: Class<*>) {
    if (art) Class.forName(owner.name, true, owner.classLoader)
}

/** Used only at the reflective invocation boundary. A resumed coroutine delivers its result directly. */
public fun invocationFailure(failure: Throwable, constructor: KClass<*>? = null): Throwable {
    if (constructor != null && failure is Error && failedInitialization(constructor.java)) return failure
    return InvocationTargetException(failure)
}

// Generated constructor calls evaluate defaults after new. If <clinit> failed, the JVM has
// already marked this owner erroneous. Native Image has no general name lookup, and Android
// lacks Lookup.ensureInitialized. Both paths reuse the loaded class and never retry <clinit>.
private fun failedInitialization(owner: Class<*>): Boolean = try {
    if (System.getProperty("org.graalvm.nativeimage.imagecode") == "runtime") {
        MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).ensureInitialized(owner)
    } else {
        Class.forName(owner.name, true, owner.classLoader)
    }
    false
} catch (_: NoClassDefFoundError) {
    true
}

internal fun KCallable<*>.sharedBody(): (Arguments) -> Any? = when (this) {
    is FunctionZero -> { _ -> invoke() }
    is FunctionOne -> { a -> invoke(a[0]) }
    is FunctionTwo -> { a -> invoke(a[0], a[1]) }
    is ReadOnlyProperty -> { a -> read(a[0]) }
    else -> throw IllegalArgumentException("Expected a shared reference for $name")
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
