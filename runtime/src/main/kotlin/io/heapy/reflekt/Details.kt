package io.heapy.reflekt

import io.heapy.reflekt.access.*
import io.heapy.reflekt.invocation.GeneratedFunction
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.jvm.internal.CallableReference
import kotlin.reflect.*
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlin.reflect.full.callSuspend
import kotlin.reflect.full.callSuspendBy

// Match KCallable.call directly, including the trailing continuation of a suspend call.
internal typealias Arguments = Array<out Any?>

internal object Missing
fun isArgumentOmitted(args: Arguments, index: Int) = args[index] === Missing

private data class BoundParameter(val original: KParameter) : KParameter by original {
    override val index get() = original.index - 1
}

private class BoundFunction(
    private val function: GeneratedFunction, private val receiver: Any?,
) : KFunction<Any?> by function {
    override val parameters = function.parameters.drop(1).map(::BoundParameter)

    override fun call(vararg args: Any?) = function.call(receiver, *args)

    override fun callBy(args: Map<KParameter, Any?>) = dispatch(args, null)

    fun dispatch(args: Map<KParameter, Any?>, continuation: Continuation<Any?>?) = function.dispatch(buildMap {
        put(function.parameters.first(), receiver)
        for (parameter in parameters) if (parameter in args) put(parameter.original, args[parameter])
    }, continuation)
}

// A hot call can reuse the catalog's own unbound reference without constructing its owner again.
// Collisions only evict a hint. Never retain caller-owned references, receivers or access grants.
private val recentFunctions = AtomicReferenceArray<GeneratedFunction>(256)

internal fun KCallable<*>.isIndexedHandle() =
    this is GeneratedFunction || this is BoundFunction || lookup() != null

private fun KCallable<*>.lookup(setter: Boolean = false): KFunction<Any?>? {
    val ref = this as? CallableReference ?: return checkedAccessor(this, setter)
    val unbound = ref.boundReceiver === CallableReference.NO_RECEIVER
    val slot = if (unbound && !setter) System.identityHashCode(this) and (recentFunctions.length() - 1) else -1
    if (slot >= 0) {
        val cached = recentFunctions[slot]
        if (cached?.reference === this) return cached
    }
    val owner = ref.owner
    val details = if (owner is KClass<*>) {
        val entry = lookup.entry(owner) ?: return null
        if (ref.name == "<init>") entry.constructorDetails else entry.details
    } else catalog.topLevel[owner]?.get(ref.signature)?.value
    if (details == null) return null
    val functions = if (setter) details.setters else details.functions
    if (unbound) {
        val result = functions[this] ?: return null
        if (slot >= 0 && result.reference === this) recentFunctions.lazySet(slot, result)
        return result
    }
    val function = functions.entries.firstOrNull { (key, _) ->
        key is CallableReference && key.signature == ref.signature
    }?.value ?: return null
    return BoundFunction(function, ref.boundReceiver)
}

@Suppress("UNCHECKED_CAST")
fun <T> indexedFunction(reference: KFunction<T>): KFunction<T> =
    reference.lookup() as? KFunction<T> ?: reference

@Suppress("UNCHECKED_CAST")
fun <T> indexedCallable(reference: KCallable<T>): KCallable<T> =
    reference.lookup() as? KCallable<T> ?: reference

@Suppress("UNCHECKED_CAST")
fun <V> indexedGetter0(property: KProperty0<V>): KProperty0.Getter<V> {
    val function = property.lookup() as? KFunction<V> ?: return property.getter
    return object : KProperty0.Getter<V>, KFunction<V> by function {
        override val property get() = property
        override val name get() = "<get-${property.name}>"
        override fun invoke() = property.get()
    }
}

@Suppress("UNCHECKED_CAST")
fun <T, V> indexedGetter1(property: KProperty1<T, V>): KProperty1.Getter<T, V> {
    val function = property.lookup() as? KFunction<V> ?: return property.getter
    return object : KProperty1.Getter<T, V>, KFunction<V> by function {
        override val property get() = property
        override val name get() = "<get-${property.name}>"
        override fun invoke(receiver: T) = property.get(receiver)
    }
}

@Suppress("UNCHECKED_CAST")
fun <T, E, V> indexedGetter2(property: KProperty2<T, E, V>): KProperty2.Getter<T, E, V> {
    val function = property.lookup() as? KFunction<V> ?: return property.getter
    return object : KProperty2.Getter<T, E, V>, KFunction<V> by function {
        override val property get() = property
        override val name get() = "<get-${property.name}>"
        override fun invoke(receiver: T, extension: E) = property.get(receiver, extension)
    }
}

fun indexedIsLateinit(property: KProperty<*>) =
    (property.lookup() as? GeneratedFunction)?.let { it.flags.isLateinit } ?: property.isLateinit

fun indexedIsConst(property: KProperty<*>) =
    (property.lookup() as? GeneratedFunction)?.let { it.flags.isConst } ?: property.isConst

@Suppress("UNCHECKED_CAST")
fun <V> indexedSetter0(property: KMutableProperty0<V>): KMutableProperty0.Setter<V> {
    val function = property.lookup(setter = true) as? KFunction<Unit> ?: return property.setter
    return object : KMutableProperty0.Setter<V>, KFunction<Unit> by function {
        override val property get() = property
        override val name get() = "<set-${property.name}>"
        override fun invoke(value: V) = property.set(value)
    }
}

@Suppress("UNCHECKED_CAST")
fun <T, V> indexedSetter1(property: KMutableProperty1<T, V>): KMutableProperty1.Setter<T, V> {
    val function = property.lookup(setter = true) as? KFunction<Unit> ?: return property.setter
    return object : KMutableProperty1.Setter<T, V>, KFunction<Unit> by function {
        override val property get() = property
        override val name get() = "<set-${property.name}>"
        override fun invoke(receiver: T, value: V) = property.set(receiver, value)
    }
}

@Suppress("UNCHECKED_CAST")
fun <T, E, V> indexedSetter2(property: KMutableProperty2<T, E, V>): KMutableProperty2.Setter<T, E, V> {
    val function = property.lookup(setter = true) as? KFunction<Unit> ?: return property.setter
    return object : KMutableProperty2.Setter<T, E, V>, KFunction<Unit> by function {
        override val property get() = property
        override val name get() = "<set-${property.name}>"
        override fun invoke(receiver: T, extension: E, value: V) = property.set(receiver, extension, value)
    }
}

fun indexedInstanceParameter(reference: KCallable<*>) =
    indexedCallable(reference).parameters.singleOrNull { it.kind == KParameter.Kind.INSTANCE }

fun indexedExtensionReceiverParameter(reference: KCallable<*>) =
    indexedCallable(reference).parameters.singleOrNull { it.kind == KParameter.Kind.EXTENSION_RECEIVER }

fun indexedValueParameters(reference: KCallable<*>) =
    indexedCallable(reference).parameters.filter { it.kind == KParameter.Kind.VALUE }

fun indexedFindParameterByName(reference: KCallable<*>, name: String) =
    indexedCallable(reference).parameters.singleOrNull { it.name == name }

private fun KFunction<*>.provided(args: Arguments) = buildMap {
    parameters.forEachIndexed { index, parameter ->
        if (!isArgumentOmitted(args, index)) put(parameter, args[index])
    }
}

/** Inherited defaults belong to the declaration that introduced them. Dispatch on the original instance. */
fun callInherited(reference: KFunction<*>, args: Arguments): Any? =
    indexedFunction(reference).run { callBy(provided(args)) }

suspend fun callInheritedSuspend(reference: KFunction<*>, args: Arguments): Any? =
    indexedCallSuspendBy(reference, indexedFunction(reference).provided(args))

@Suppress("UNCHECKED_CAST")
suspend fun <R> indexedCallSuspend(reference: KCallable<R>, vararg args: Any?): R {
    val function = checkedInvocation(reference) ?: reference.lookup() ?: return reference.callSuspend(*args)
    if (!function.isSuspend) return function.call(*args) as R
    return suspendCoroutineUninterceptedOrReturn<Any?> { continuation ->
        function.call(*args, continuation)
    } as R
}

@Suppress("UNCHECKED_CAST")
suspend fun <R> indexedCallSuspendBy(reference: KCallable<R>, args: Map<KParameter, Any?>): R {
    val function = checkedInvocation(reference) ?: reference.lookup() ?: return reference.callSuspendBy(args)
    if (!function.isSuspend) return function.callBy(args) as R
    return suspendCoroutineUninterceptedOrReturn<Any?> { continuation ->
        when (function) {
            is GeneratedFunction -> function.dispatch(args, continuation)
            is BoundFunction -> function.dispatch(args, continuation)
            else -> error("Expected an indexed function")
        }
    } as R
}
