package io.heapy.reflekt.resolution

import io.heapy.reflekt.access.*
import io.heapy.reflekt.index.Lookup
import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.index.Registry
import io.heapy.reflekt.index.fallback
import io.heapy.reflekt.index.indexedEntry
import io.heapy.reflekt.model.ParameterMetadata
import io.heapy.reflekt.platform.PlatformFallback
import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.ClassMetadata
import kotlin.coroutines.Continuation
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.ClassBasedDeclarationContainer
import kotlin.jvm.internal.PropertyReference
import kotlin.reflect.*

internal fun KCallable<*>.lookup(setter: Boolean = false): KFunction<Any?>? {
    if (this is SharedFunction && !setter) {
        val linked = canonical
        if (linked is GeneratedFunction && linked.restricted) {
            return protect(CheckedFunction(linked, publicGrant(this, linked.flags.bits)))
        }
        if (linked != null) return linked
        val value = Registry.of(declaringClass).lookup.resolveCallable(this)
        if (value is GeneratedFunction) link(value)
        return value
    }
    if (this !is CallableReference || isAccessView()) return checkedAccessor(this, setter)
    val source = when {
        // The shared adapters live in the runtime loader. Their declarations may belong to a child.
        this is ReadOnlyProperty -> declaringClass
        this is ProtectedEnumMethod -> declaringClass
        this is SharedFunction -> declaringClass
        else -> null
    }
    val known = if (source == null) null else Registry.of(source).lookup
    return known.resolveCallable(this, setter)
}

// Probe an already published identity cache before asking an arbitrary reference for its owner.
// A host reference can name a child declaration even while host services are being discovered.
internal fun Lookup?.resolveCallable(ref: CallableReference, setter: Boolean = false): KFunction<Any?>? {
    val receiver = ref.boundReceiver
    val cacheable = receiver === CallableReference.NO_RECEIVER && !setter && ref !is SharedFunction
    val local = if (cacheable) this ?: Registry.publishedPrimary else null
    val hit = local?.calls?.get(ref)
    if (hit != null) return hit
    val owner = ref.owner ?: return null
    val lookup = this ?: Registry.of((owner as? ClassBasedDeclarationContainer)?.jClass ?: ref.javaClass).lookup
    if (cacheable && lookup !== local) {
        val entry = lookup.calls[ref]
        if (entry != null) return entry
    }
    val target = lookup.resolveDeclaration(ref, owner, setter, receiver)
    if (cacheable && target is GeneratedFunction) lookup.calls.remember(ref, target, receiver)
    return target
}

private fun Lookup.resolveDeclaration(
    ref: CallableReference, owner: KDeclarationContainer, setter: Boolean, receiver: Any?,
): KFunction<Any?>? {
    val details = declarations(ref, owner) ?: return null
    val functions = if (setter) details.setters else details.functions
    if (receiver === CallableReference.NO_RECEIVER) {
        val fn = functions[ref]
        if (fn != null) {
            val grant = details.grantFor(fn, ref) ?: return fn
            val checked = CheckedFunction(fn, grant)
            // Building this table may have linked a retained handle during its first lookup.
            return if (ref is SharedFunction && fn.reference === ref) ref.protect(checked) else checked
        }
    }
    val contexts = ref.boundContexts()
    if (contexts == null && receiver === CallableReference.NO_RECEIVER) return null
    for ((key, fn) in functions) {
        if (key is CallableReference && key.matches(ref)) {
            val identity = if (contexts == null) receiver else ref
            return BoundFunction(fn, receiver, contexts, identity, details.grantFor(fn, ref))
        }
    }
    return null
}

/** A shared stdlib may own the reference object while its declaration and provider live in a plugin. */
public fun callableFallback(reference: KCallable<*>): PlatformFallback =
    declarationFallback(reference) ?: fallback

private fun declarationFallback(reference: KCallable<*>): PlatformFallback? {
    val target = (reference as? KProperty.Accessor<*>)?.property ?: reference
    val owner = (declarationReference(target) as? CallableReference)?.owner as? ClassBasedDeclarationContainer ?: return null
    return Registry.of(owner.jClass).fallback
}

private fun Lookup.declarations(ref: CallableReference, owner: KDeclarationContainer): ClassMetadata? {
    if (owner !is KClass<*>) return all.topLevel[owner]?.get(ref.signature)?.value
    val entry = entry(owner) ?: return null
    return if (ref.name == "<init>") entry.constructorDetails else entry.details
}

// A private field's nominal getter signature may also belong to a real function.
private fun CallableReference.matches(other: CallableReference) =
    name == other.name && (this is PropertyReference) == (other is PropertyReference) && signature == other.signature

// The getter owns both accessor flags, even when the first lookup requests the setter.
private fun ClassMetadata.grantFor(fn: GeneratedFunction, ref: CallableReference): AccessGrant? =
    if (fn.restricted) publicGrant(ref, functions.getValue(fn.reference).flags.bits) else null

/** Reuse the bound slots. Only an unindexed parent needs Full's own named argument keys. */
public fun callInherited(reference: KFunction<*>, args: Arguments, completion: Continuation<Any?>?): Any? {
    // Only the compiler's unbound parent reference may forward an already checked default call.
    val parent = declarationOf(reference.lookup())
    // The existing argument array already ends with the original continuation.
    if (parent != null) return parent.dispatch(args, null)
    val full = callableFallback(reference)
    return full.invokeInherited(reference, args, completion)
}

@Suppress("UNCHECKED_CAST")
public fun <T> indexedFunction(reference: KFunction<T>): KFunction<T> =
    reference.lookup() as? KFunction<T> ?: reference

@Suppress("UNCHECKED_CAST")
public fun <T> indexedCallable(reference: KCallable<T>): KCallable<T> =
    reference.lookup() as? KCallable<T> ?: reference

/** Generated annotations are already expanded. Full also knows how to open a JVM repeatable container. */
public fun <A : Annotation> annotationMatches(element: KAnnotatedElement, annotation: KClass<A>): List<A> {
    val table = when (element) {
        is KClass<*> -> indexedEntry(element)?.details?.annotations
            ?: return fallback(element).annotations(element, annotation)
        is IndexedInvoker, is ViewParameter -> element.annotations
        is ParameterMetadata -> element.metadata
        is KCallable<*> -> element.lookup()?.annotations
        else -> null
    }
    if (table != null) return table.filterIsInstance(annotation.java)
    val provider = if (element is KCallable<*>) declarationFallback(element) else null
    val full = provider ?: Registry.context().fallback
    return full?.annotations(element, annotation) ?: element.annotations.filterIsInstance(annotation.java)
}

/** Runtime annotation classes mapped to the names of their own annotations, without constructing annotation proxies. */
public fun ClassMetadata.annotationTypesOf(member: KCallable<*>): Map<KClass<out Annotation>, List<String>>? =
    annotationTypes?.get(declarationReference(member))

public fun ClassMetadata.declaredCallables(): Sequence<KCallable<*>> =
    functions.values.asSequence().filter { it.flags.isDeclared && !it.flags.isStatic }.map { expose(it.reference) }

public fun TypeEntry.matchingConstructors(matches: (KFunction<*>, KType) -> Boolean): List<KFunction<*>>? {
    val details = constructorDetails
    if (!details.completeness.constructors) return null
    val result = ArrayList<KFunction<*>>()
    for (fn in details.functions.values) {
        if (!fn.flags.isConstructor || fn.visibility != KVisibility.PUBLIC) continue
        val constructor = fn.reference as KFunction<*>
        if (matches(constructor, fn.signature)) result.add(constructor)
    }
    return result
}
