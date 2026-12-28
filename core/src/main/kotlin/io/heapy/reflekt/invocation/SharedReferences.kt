package io.heapy.reflekt.invocation

import java.lang.invoke.MethodHandles
import java.lang.reflect.InvocationTargetException
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.jvm.internal.PropertyReference1Impl
import kotlin.reflect.KCallable
import kotlin.reflect.KClass
import kotlin.reflect.KFunction
import kotlin.reflect.KProperty1

/** FunctionReference supplies the arity check. Linked handles reuse the same binder as call. */
internal class SharedFunction(
    arity: Int, val declaringClass: Class<*>, name: String, signature: String,
    @JvmField val body: ((Arguments) -> Any?)?,
) : FunctionReferenceImpl(arity, declaringClass, name, signature, 0),
    Function0<Any?>, Function1<Any?, Any?>, Function2<Any?, Any?, Any?> {
    @Transient @Volatile
    var canonical: GeneratedFunction? = null
        private set

    @Synchronized fun link(target: GeneratedFunction) {
        if (target.reference !== this) return
        check(canonical == null || canonical === target)
        canonical = target
    }

    private fun typed(vararg arguments: Any?): Any? =
        if (body != null) body(arguments) else checkNotNull(canonical).dispatch(arguments, null)

    override fun invoke() = typed()
    override fun invoke(receiver: Any?) = typed(receiver)
    override fun invoke(first: Any?, second: Any?) = typed(first, second)
}

internal class ReadOnlyProperty(
    val declaringClass: Class<*>, name: String, signature: String, val read: (Any?) -> Any?,
) : PropertyReference1Impl(declaringClass, name, signature, 0) {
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
    is SharedFunction -> requireNotNull(body)
    is ReadOnlyProperty -> { a -> read(a[0]) }
    else -> throw IllegalArgumentException("Expected a shared reference for $name")
}

/** A compiler-created reference belongs to its builder. It is linked before publication. */
public fun sharedFunctionReference(type: KClass<*>, name: String, signature: String, arity: Int): KFunction<*> {
    require(arity in 0..2)
    return SharedFunction(arity, type.java, name, signature, null)
}

@Suppress("UNCHECKED_CAST")
public fun sharedFunction(type: KClass<*>, name: String, signature: String, body: Function<*>): KFunction<*> =
    when (body) {
        is Function0<*> -> SharedFunction(0, type.java, name, signature) { body() }
        is Function1<*, *> -> SharedFunction(1, type.java, name, signature) { (body as (Any?) -> Any?)(it[0]) }
        is Function2<*, *, *> -> SharedFunction(2, type.java, name, signature) { (body as (Any?, Any?) -> Any?)(it[0], it[1]) }
        else -> error("Unsupported function arity for $signature")
    }

@Suppress("UNCHECKED_CAST")
public fun sharedProperty(type: KClass<*>, name: String, signature: String, read: Function1<*, *>): KProperty1<*, *> =
    ReadOnlyProperty(type.java, name, signature, read as (Any?) -> Any?)
