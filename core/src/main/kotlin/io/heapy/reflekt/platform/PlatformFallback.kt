package io.heapy.reflekt.platform

import io.heapy.reflekt.invocation.Arguments
import io.heapy.reflekt.model.ClassOperation
import kotlin.coroutines.Continuation
import kotlin.reflect.*

/** Optional provider for class and type facts the generated index cannot prove. */
public interface PlatformFallback {
    public fun classValue(type: KClass<*>, operation: ClassOperation): Any?
    public fun annotationDefault(type: KClass<*>, name: String): Any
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
