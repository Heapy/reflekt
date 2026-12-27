package io.heapy.reflekt.platform

import io.heapy.reflekt.ClassOperation
import io.heapy.reflekt.Arguments
import io.heapy.reflekt.index.Registry
import kotlin.coroutines.Continuation
import kotlin.jvm.internal.ClassBasedDeclarationContainer
import kotlin.reflect.*

/** Optional provider for class and type facts the generated index cannot prove. */
public interface PlatformFallback {
    public fun classValue(type: KClass<*>, operation: ClassOperation): Any?
    public fun isSubtype(type: KType, other: KType): Boolean
    public fun createType(
        classifier: KClassifier, arguments: List<KTypeProjection>, nullable: Boolean, annotations: List<Annotation>,
    ): KType
    public fun <A : Annotation> annotations(element: KAnnotatedElement, annotation: KClass<A>): List<A>
    public fun accessible(reference: KCallable<*>): Boolean
    public fun setAccessible(reference: KCallable<*>, value: Boolean)
    public suspend fun <R> callSuspend(reference: KCallable<R>, args: Array<out Any?>): R
    public suspend fun <R> callSuspendBy(reference: KCallable<R>, args: Map<KParameter, Any?>): R
    public fun invokeInherited(reference: KFunction<*>, args: Arguments, completion: Continuation<Any?>?): Any?
}

public fun fallback(type: KClassifier): PlatformFallback =
    (type as? ClassBasedDeclarationContainer)?.let { Registry.of(it.jClass).fallback } ?: fallback

public val fallback: PlatformFallback
    get() = Registry.context().fallback ?: throw UnsupportedOperationException(
        "No Reflekt metadata for this operation. Index the declaration or enable reflekt { fallback.set(true) }.",
    )
