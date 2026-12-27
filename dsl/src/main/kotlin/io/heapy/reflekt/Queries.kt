package io.heapy.reflekt

import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.index.catalog
import io.heapy.reflekt.index.indexedEntry
import io.heapy.reflekt.metadata.ClassMetadata
import io.heapy.reflekt.resolution.annotationTypesOf
import io.heapy.reflekt.resolution.declaredCallables
import io.heapy.reflekt.resolution.indexedCallable
import io.heapy.reflekt.resolution.indexedFunction
import io.heapy.reflekt.runtime.*
import kotlin.reflect.*

/** Scopes are applied before opening a class's lazy metadata. Only indexed declarations are searched. */
public class CallableQuery<C : KCallable<*>> internal constructor(
    private val declarations: (ClassMetadata) -> Sequence<C>,
    private val owners: (TypeEntry) -> Boolean = { true },
    private val predicate: (C) -> Boolean = { true },
) {
    private fun scope(test: (TypeEntry) -> Boolean) = CallableQuery(declarations, { owners(it) && test(it) }, predicate)
    public fun inPackage(name: String): CallableQuery<C> = scope { it.type.java.packageName == name }
    public fun declaredIn(owner: KClass<*>): CallableQuery<C> = scope { it.type == owner }
    public fun filter(test: (C) -> Boolean): CallableQuery<C> = CallableQuery(declarations, owners) { predicate(it) && test(it) }
    public fun named(name: String): CallableQuery<C> = filter { it.name == name }
    public inline fun <reified A : Annotation> withAnnotation(): CallableQuery<C> = withAnnotation(A::class)
    public fun withAnnotation(type: KClass<out Annotation>): CallableQuery<C> = whereAnnotated { details, member ->
        details.annotationTypesOf(member)?.containsKey(type) ?: indexedAnnotations(member).any { it.annotationClass == type }
    }
    public inline fun <reified A : Annotation> withMetaAnnotation(): CallableQuery<C> = withMetaAnnotation(A::class)
    public fun withMetaAnnotation(type: KClass<out Annotation>): CallableQuery<C> = whereAnnotated { details, member ->
        // An indexed dependency may have changed since this caller was compiled.
        details.annotationTypesOf(member)?.any { (marker, names) ->
            type.qualifiedName in (indexedEntry(marker)?.annotations ?: names)
        } ?: indexedAnnotations(member).hasMetaAnnotation(type)
    }

    private fun whereAnnotated(test: (ClassMetadata, C) -> Boolean) = CallableQuery(
        declarations = { details -> declarations(details).filter { predicate(it) && test(details, it) } },
        owners = owners,
    )

    public inline fun <reified R> returning(): CallableQuery<C> = returning(typeOf<R>())
    public fun returning(type: KType): CallableQuery<C> = filter { indexedCallable(it).returnType == type }
    public fun withParameters(vararg types: KType): CallableQuery<C> =
        filter { indexedValueParameters(it).map(KParameter::type) == types.toList() }
    public fun toList(): List<C> = catalog.types.values.asSequence().filter(owners)
        .flatMap { declarations(it.details) }.filter(predicate).toList()
    public fun toSet(): Set<C> = toList().toSet()
}

private fun List<Annotation>.hasMetaAnnotation(type: KClass<out Annotation>): Boolean {
    var external = false
    for (annotation in this) {
        val entry = indexedEntry(annotation.annotationClass)
        if (entry == null) external = true
        else if (type.qualifiedName in entry.annotations) return true
    }
    // A known match wins regardless of annotation order. Consult Full only for unresolved types.
    return external && any {
        val owner = it.annotationClass
        indexedEntry(owner) == null && try {
            indexedAnnotationsOf(owner, type).isNotEmpty()
        } catch (missing: UnsupportedOperationException) {
            throw UnsupportedOperationException(
                "Index ${owner.qualifiedName} to read its meta-annotations or enable reflekt { fallback.set(true) }.",
                missing,
            )
        }
    }
}

public inline fun <reified T> CallableQuery<KProperty<*>>.ofType(): CallableQuery<KProperty<*>> = returning(typeOf<T>())
public fun CallableQuery<KProperty<*>>.mutable(): CallableQuery<KProperty<*>> = filter { it is KMutableProperty<*> }
public fun CallableQuery<KFunction<*>>.suspending(): CallableQuery<KFunction<*>> = filter { indexedFunction(it).isSuspend }

internal inline fun <reified C : KCallable<*>> declarations() = CallableQuery<C>(declarations = { details ->
    details.declaredCallables().filterIsInstance<C>()
})
