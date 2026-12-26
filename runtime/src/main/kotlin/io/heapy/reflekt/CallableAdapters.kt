package io.heapy.reflekt

import io.heapy.reflekt.resolution.lookup
import io.heapy.reflekt.resolution.invoker
import io.heapy.reflekt.invocation.invokeSuspending
import io.heapy.reflekt.invocation.invokeSuspendingBy
import kotlin.reflect.*
import kotlin.reflect.full.callSuspend
import kotlin.reflect.full.callSuspendBy

@Suppress("UNCHECKED_CAST")
fun <T> indexedFunction(reference: KFunction<T>): KFunction<T> =
    reference.lookup() as? KFunction<T> ?: reference

@Suppress("UNCHECKED_CAST")
fun <T> indexedCallable(reference: KCallable<T>): KCallable<T> =
    reference.lookup() as? KCallable<T> ?: reference

fun indexedInstanceParameter(reference: KCallable<*>) =
    indexedCallable(reference).parameters.singleOrNull { it.kind == KParameter.Kind.INSTANCE }

fun indexedExtensionReceiverParameter(reference: KCallable<*>) =
    indexedCallable(reference).parameters.singleOrNull { it.kind == KParameter.Kind.EXTENSION_RECEIVER }

fun indexedValueParameters(reference: KCallable<*>) =
    indexedCallable(reference).parameters.filter { it.kind == KParameter.Kind.VALUE }

fun indexedFindParameterByName(reference: KCallable<*>, name: String) =
    indexedCallable(reference).parameters.singleOrNull { it.name == name }

@Suppress("UNCHECKED_CAST")
suspend fun <R> indexedCallSuspend(reference: KCallable<R>, vararg args: Any?): R {
    val function = reference.invoker() ?: return reference.callSuspend(*args)
    return function.invokeSuspending(args) as R
}

@Suppress("UNCHECKED_CAST")
suspend fun <R> indexedCallSuspendBy(reference: KCallable<R>, args: Map<KParameter, Any?>): R {
    val function = reference.invoker() ?: return reference.callSuspendBy(args)
    return function.invokeSuspendingBy(args) as R
}
