package io.heapy.reflekt

import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.resolution.declaredCallables
import io.heapy.reflekt.metadata.ClassMetadata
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
    public fun withAnnotation(type: KClass<out Annotation>): CallableQuery<C> = filter { c ->
        indexedAnnotations(c).any { it.annotationClass == type }
    }
    public inline fun <reified A : Annotation> withMetaAnnotation(): CallableQuery<C> = withMetaAnnotation(A::class)
    public fun withMetaAnnotation(type: KClass<out Annotation>): CallableQuery<C> = filter { c ->
        indexedAnnotations(c).any { type.qualifiedName in indexedEntry(it.annotationClass)?.annotations.orEmpty() }
    }
    public inline fun <reified R> returning(): CallableQuery<C> = returning(typeOf<R>())
    public fun returning(type: KType): CallableQuery<C> = filter { indexedCallable(it).returnType == type }
    public fun withParameters(vararg types: KType): CallableQuery<C> =
        filter { indexedValueParameters(it).map(KParameter::type) == types.toList() }
    public fun toList(): List<C> = catalog.types.values.asSequence().filter(owners)
        .flatMap { declarations(it.details) }.filter(predicate).toList()
    public fun toSet(): Set<C> = toList().toSet()
}

public inline fun <reified T> CallableQuery<KProperty<*>>.ofType(): CallableQuery<KProperty<*>> = returning(typeOf<T>())
public fun CallableQuery<KProperty<*>>.mutable(): CallableQuery<KProperty<*>> = filter { it is KMutableProperty<*> }
public fun CallableQuery<KFunction<*>>.suspending(): CallableQuery<KFunction<*>> = filter { indexedFunction(it).isSuspend }

internal inline fun <reified C : KCallable<*>> declarations() = CallableQuery<C>(declarations = { details ->
    details.declaredCallables().filterIsInstance<C>()
})
