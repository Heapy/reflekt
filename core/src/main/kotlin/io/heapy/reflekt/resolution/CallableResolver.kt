package io.heapy.reflekt.resolution

import io.heapy.reflekt.*
import io.heapy.reflekt.access.*
import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.index.Lookup
import io.heapy.reflekt.index.Registry
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.ClassBasedDeclarationContainer
import kotlin.reflect.*

internal fun KCallable<*>.isIndexedHandle() =
    this is IndexedInvoker || lookup() != null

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
        // A plugin can emit a reference to a class or file facade belonging to its host.
        javaClass.classLoader !== ReflektIndex::class.java.classLoader ->
            (owner as? ClassBasedDeclarationContainer)?.jClass ?: javaClass
        else -> javaClass
    }
    return Registry.of(source).lookup.resolveCallable(this, setter)
}

internal fun Lookup.resolveCallable(ref: CallableReference, setter: Boolean = false): KFunction<Any?>? {
    val unbound = ref.boundReceiver === CallableReference.NO_RECEIVER
    val cacheable = unbound && !setter && ref !is SharedFunction
    if (cacheable) calls[ref]?.let { return it }
    val owner = ref.owner
    val details = if (owner is KClass<*>) {
        val entry = entry(owner) ?: return null
        if (ref.name == "<init>") entry.constructorDetails else entry.details
    } else all.topLevel[owner]?.get(ref.signature)?.value
    if (details == null) return null
    val functions = if (setter) details.setters else details.functions
    if (unbound) {
        val result = functions[ref] ?: return null
        if (cacheable) calls.remember(ref, result)
        return result
    }
    val function = functions.entries.firstOrNull { (key, _) ->
        key is CallableReference && key.signature == ref.signature
    }?.value ?: return null
    return BoundFunction(function, ref.boundReceiver)
}

public fun KCallable<*>.invoker(): IndexedInvoker? {
    if (this is IndexedInvoker) return this
    checkedInvocation(this)?.let { return it }
    val resolved = lookup() ?: return null
    return resolved as? IndexedInvoker ?: checkedInvocation(resolved)
}
