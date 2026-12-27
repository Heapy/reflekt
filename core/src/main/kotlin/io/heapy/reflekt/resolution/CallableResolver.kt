package io.heapy.reflekt.resolution

import io.heapy.reflekt.access.*
import io.heapy.reflekt.index.Lookup
import io.heapy.reflekt.index.ReflektIndex
import io.heapy.reflekt.index.Registry
import io.heapy.reflekt.index.fallback
import io.heapy.reflekt.platform.PlatformFallback
import io.heapy.reflekt.invocation.*
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.ClassBasedDeclarationContainer
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.jvm.internal.PropertyReference
import kotlin.reflect.*

internal fun KCallable<*>.lookup(setter: Boolean = false): KFunction<Any?>? {
    if (this is SharedFunction && !setter) {
        canonical?.let { return it }
        val value = Registry.of(declaringClass).lookup.resolveCallable(this)
        if (value is GeneratedFunction) link(value)
        return value
    }
    if (this !is CallableReference) return checkedAccessor(this, setter)
    val source = when {
        this is DeclaredReference -> declaringClass
        // A plugin can reference its host, and the shared stdlib can carry a plugin's declaration.
        this is PropertyReference || javaClass === FunctionReferenceImpl::class.java ||
            javaClass.classLoader !== ReflektIndex::class.java.classLoader ->
            (owner as? ClassBasedDeclarationContainer)?.jClass ?: javaClass
        else -> javaClass
    }
    return Registry.of(source).lookup.resolveCallable(this, setter)
}

internal fun Lookup.resolveCallable(ref: CallableReference, setter: Boolean = false): KFunction<Any?>? {
    val receiver = ref.boundReceiver
    val cacheable = receiver === CallableReference.NO_RECEIVER && !setter && ref !is SharedFunction
    if (cacheable) calls[ref]?.let { return it }
    val target = resolveDeclaration(ref, setter, receiver)
    if (cacheable && target is GeneratedFunction) calls.remember(ref, target, receiver)
    return target
}

@OptIn(ExperimentalContextParameters::class)
private fun Lookup.resolveDeclaration(ref: CallableReference, setter: Boolean, receiver: Any?): KFunction<Any?>? {
    val owner = ref.owner
    val details = if (owner is KClass<*>) {
        val entry = entry(owner) ?: return null
        if (ref.name == "<init>") entry.constructorDetails else entry.details
    } else all.topLevel[owner]?.get(ref.signature)?.value
    if (details == null) return null
    val functions = if (setter) details.setters else details.functions
    if (receiver === CallableReference.NO_RECEIVER) functions[ref]?.let { return it }
    val contexts = if (KotlinVersion.CURRENT.isAtLeast(2, 5)) ref.getBoundContextArguments() else null
    if (contexts == null && receiver === CallableReference.NO_RECEIVER) return null
    for ((key, fn) in functions) {
        if (key is CallableReference && key.signature == ref.signature)
            return if (contexts == null) BoundFunction(fn, receiver) else BoundFunction(fn, receiver, contexts, ref)
    }
    return null
}

/** A shared stdlib may own the reference object while its declaration and provider live in a plugin. */
public fun callableFallback(reference: KCallable<*>): PlatformFallback {
    val target = (reference as? KProperty.Accessor<*>)?.property ?: reference
    val owner = (declarationReference(target) as? CallableReference)?.owner as? ClassBasedDeclarationContainer
    return owner?.let { Registry.of(it.jClass).fallback } ?: fallback
}

public fun KCallable<*>.invoker(): IndexedInvoker? = this as? IndexedInvoker ?: lookup() as? IndexedInvoker

@Suppress("UNCHECKED_CAST")
public fun <T> indexedFunction(reference: KFunction<T>): KFunction<T> =
    reference.lookup() as? KFunction<T> ?: reference

@Suppress("UNCHECKED_CAST")
public fun <T> indexedCallable(reference: KCallable<T>): KCallable<T> =
    reference.lookup() as? KCallable<T> ?: reference
