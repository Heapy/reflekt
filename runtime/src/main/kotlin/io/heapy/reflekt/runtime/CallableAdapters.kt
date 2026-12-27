package io.heapy.reflekt.runtime

import io.heapy.reflekt.invocation.IndexedInvoker
import io.heapy.reflekt.resolution.callableFallback
import io.heapy.reflekt.resolution.indexedCallable
import kotlin.reflect.*

private fun KCallable<*>.singleParameter(kind: KParameter.Kind?, name: String?): KParameter? {
    var found: KParameter? = null
    for (parameter in indexedCallable(this).parameters) {
        val matches = if (kind == null) parameter.name == name else parameter.kind == kind
        if (!matches) continue
        if (found != null) return null
        found = parameter
    }
    return found
}

public fun indexedInstanceParameter(reference: KCallable<*>): KParameter? =
    reference.singleParameter(KParameter.Kind.INSTANCE, name = null)

public fun indexedExtensionReceiverParameter(reference: KCallable<*>): KParameter? =
    reference.singleParameter(KParameter.Kind.EXTENSION_RECEIVER, name = null)

private fun KCallable<*>.parametersOfKind(kind: KParameter.Kind): List<KParameter> {
    val inputs = indexedCallable(this).parameters
    val result = ArrayList<KParameter>()
    for (parameter in inputs) if (parameter.kind == kind) result.add(parameter)
    return result
}

public fun indexedValueParameters(reference: KCallable<*>): List<KParameter> =
    reference.parametersOfKind(KParameter.Kind.VALUE)

@OptIn(ExperimentalContextParameters::class)
public fun indexedContextParameters(reference: KCallable<*>): List<KParameter> =
    reference.parametersOfKind(KParameter.Kind.CONTEXT)

public fun indexedFindParameterByName(reference: KCallable<*>, name: String): KParameter? =
    reference.singleParameter(kind = null, name = name)

@Suppress("UNCHECKED_CAST")
public suspend fun <R> indexedCallSuspend(reference: KCallable<R>, vararg args: Any?): R {
    if (reference is KProperty.Accessor<*>) return reference.call(*args)
    val function = indexedCallable(reference) as? IndexedInvoker
        ?: return callableFallback(reference).callSuspend(reference, args)
    return function.invokeSuspending(args) as R
}

@Suppress("UNCHECKED_CAST")
public suspend fun <R> indexedCallSuspendBy(reference: KCallable<R>, args: Map<KParameter, Any?>): R {
    if (reference is KProperty.Accessor<*>) return reference.callBy(args)
    val function = indexedCallable(reference) as? IndexedInvoker
        ?: return callableFallback(reference).callSuspendBy(reference, args)
    return function.invokeSuspendingBy(args) as R
}
