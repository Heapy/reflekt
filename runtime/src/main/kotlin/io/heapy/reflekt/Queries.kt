package io.heapy.reflekt

import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.access.*
import io.heapy.reflekt.metadata.ClassMetadata
import kotlin.reflect.*

/** Scopes are applied before opening a class's lazy metadata. Only indexed declarations are searched. */
class CallableQuery<C : KCallable<*>> internal constructor(
    private val declarations: (ClassMetadata) -> Sequence<C>,
    private val owners: (TypeEntry) -> Boolean = { true },
    private val predicate: (C) -> Boolean = { true },
) {
    private fun scope(test: (TypeEntry) -> Boolean) = CallableQuery(declarations, { owners(it) && test(it) }, predicate)
    fun inPackage(name: String) = scope { it.type.java.packageName == name }
    fun declaredIn(owner: KClass<*>) = scope { it.type == owner }
    fun filter(test: (C) -> Boolean) = CallableQuery(declarations, owners) { predicate(it) && test(it) }
    fun named(name: String) = filter { it.name == name }
    inline fun <reified A : Annotation> withAnnotation() = withAnnotation(A::class)
    fun withAnnotation(type: KClass<out Annotation>) = filter { c ->
        indexedAnnotations(c).any { it.annotationClass == type }
    }
    inline fun <reified A : Annotation> withMetaAnnotation() = withMetaAnnotation(A::class)
    fun withMetaAnnotation(type: KClass<out Annotation>) = filter { c ->
        indexedAnnotations(c).any { type.qualifiedName in lookup.entry(it.annotationClass)?.annotations.orEmpty() }
    }
    inline fun <reified R> returning() = returning(typeOf<R>())
    fun returning(type: KType) = filter { indexedCallable(it).returnType == type }
    fun withParameters(vararg types: KType) = filter { indexedValueParameters(it).map(KParameter::type) == types.toList() }
    fun toList(): List<C> = catalog.types.values.asSequence().filter(owners)
        .flatMap { declarations(it.details) }.filter(predicate).toList()
    fun toSet(): Set<C> = toList().toSet()
}

inline fun <reified T> CallableQuery<KProperty<*>>.ofType() = returning(typeOf<T>())
fun CallableQuery<KProperty<*>>.mutable() = filter { it is KMutableProperty<*> }
fun CallableQuery<KFunction<*>>.suspending() = filter { indexedFunction(it).isSuspend }

internal inline fun <reified C : KCallable<*>> declarations() = CallableQuery<C>(declarations = { details ->
    details.functions.asSequence().filter { (_, fn) -> fn.flags.isDeclared && !fn.flags.isStatic }
        .map { details.expose(it.key) }.filterIsInstance<C>()
})
