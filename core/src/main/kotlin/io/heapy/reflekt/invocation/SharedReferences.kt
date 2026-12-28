package io.heapy.reflekt.invocation

import java.io.NotSerializableException
import java.lang.invoke.MethodHandles
import java.lang.reflect.InvocationTargetException
import kotlin.jvm.internal.ClassReference
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.jvm.internal.PropertyReference1Impl
import kotlin.reflect.KCallable
import kotlin.reflect.KClass
import kotlin.reflect.KFunction
import kotlin.reflect.KProperty1

// The JVM factory can supply Full type tokens even when no fallback adapter is installed.
@JvmField internal val fullReferences = Any::class !is ClassReference

/** FunctionReference supplies the arity check. Linked handles reuse the same binder as call. */
internal class SharedFunction(
    arity: Int, declaringClass: Class<*>, name: String, signature: String,
) : FunctionReferenceImpl(arity, declaringClass, name, signature, 0),
    Function0<Any?>, Function1<Any?, Any?>, Function2<Any?, Any?, Any?> {
    @Transient @Volatile
    var canonical: InvocationView? = null
        private set

    @Transient @Volatile
    private var pair: PairInvoker? = null

    @Synchronized fun link(target: GeneratedFunction) {
        if (target.reference !== this) return
        val installed = canonical
        if (installed != null) {
            check(installed.declaration === target) {
                "A shared function handle belongs to one metadata table"
            }
            return
        }
        val body = target.body as? PairInvoker
        // Publish the canonical target before its scalar entry. Racing calls can still use
        // its array adapter, and failures always see metadata for the exact body invoked.
        canonical = target
        if (!target.requiresAccess(defaults = false)) pair = body
    }

    // Only the resolver can provide a checked view for this handle. Racing lookups share
    // the same installed view, never a grant belonging to a different declaration.
    @Synchronized fun protect(view: InvocationView): InvocationView {
        require(view !is BoundFunction)
        val current = checkNotNull(canonical)
        check(current.declaration === view.declaration)
        if (current !== view.declaration) return current
        canonical = view
        return view
    }

    // FunctionReferenceImpl inherits Serializable. A registry link and its owner-local access state
    // cannot cross an object stream. Reject legacy streams that omitted the transient link too.
    private fun writeReplace(): Any = throw NotSerializableException(javaClass.name)
    private fun readResolve(): Any = writeReplace()

    private fun target(): IndexedInvoker {
        val target = checkNotNull(canonical)
        // A provider can invoke its retained handle before its first registry lookup.
        if (target is GeneratedFunction && target.requiresAccess(defaults = false)) throw IllegalAccessException()
        return target
    }

    override fun invoke() = target().dispatch(emptyArray(), null)
    override fun invoke(receiver: Any?) = target().dispatch(arrayOf(receiver), null)
    override fun invoke(first: Any?, second: Any?): Any? {
        val invoke = pair
        if (invoke != null) return try {
            invoke.invokePair(first, second)
        } catch (cause: Throwable) {
            throw (target() as GeneratedFunction).failure(cause, false, null, first, second, null)
        }
        return target().dispatch(arrayOf(first, second), null)
    }
}

internal class ReadOnlyProperty(
    @JvmField val declaringClass: Class<*>, name: String, signature: String, @JvmField val read: (Any?) -> Any?,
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
public fun invocationFailure(failure: Throwable, owner: KClass<*>? = null): Throwable {
    if (owner != null && failure is Error) try {
        initialize(owner.java)
    } catch (_: NoClassDefFoundError) {
        return failure
    }
    return InvocationTargetException(failure)
}

// Generated calls enter the constructor or static owner before user code. If <clinit> failed, the JVM has
// already marked this owner erroneous. Native Image has no general name lookup, and Android
// lacks Lookup.ensureInitialized. Both paths reuse the loaded class and never retry <clinit>.
internal fun initialize(owner: Class<*>) {
    if (System.getProperty("org.graalvm.nativeimage.imagecode") == "runtime") {
        MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).ensureInitialized(owner)
    } else {
        Class.forName(owner.name, true, owner.classLoader)
    }
}

/** A handle belongs to one declaration in one registry. Create a fresh handle inside each metadata builder. */
public fun sharedFunctionReference(type: KClass<*>, name: String, signature: String, arity: Int): KFunction<*> {
    require(arity in 0..2)
    return SharedFunction(arity, type.java, name, signature)
}

@Suppress("UNCHECKED_CAST")
public fun sharedProperty(type: KClass<*>, name: String, signature: String, read: Function1<*, *>): KProperty1<*, *> =
    ReadOnlyProperty(type.java, name, signature, read as (Any?) -> Any?)
