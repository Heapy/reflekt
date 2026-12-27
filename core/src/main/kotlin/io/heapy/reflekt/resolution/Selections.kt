package io.heapy.reflekt.resolution

import io.heapy.reflekt.access.declarationReference
import io.heapy.reflekt.access.expose
import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.metadata.ClassMetadata
import kotlin.reflect.*

/** Only unambiguous public declarations can bypass enumeration without a new access grant. */
public fun TypeEntry.uniqueMember(name: String, invoke: Boolean): KCallable<*>? {
    val result = unique(name) ?: return null
    return if (invoke) result else result.reference
}

public fun TypeEntry.uniqueConstructor(invoke: Boolean): KFunction<*>? {
    val result = constructors.single ?: return null
    return if (invoke) result else result.reference as KFunction<*>
}

/** Runtime annotation classes mapped to the names of their own annotations, without constructing annotation proxies. */
public fun ClassMetadata.annotationTypesOf(member: KCallable<*>): Map<KClass<out Annotation>, List<String>>? =
    annotationTypes?.get(declarationReference(member))

public fun ClassMetadata.declaredCallables(): Sequence<KCallable<*>> =
    functions.values.asSequence().filter { it.flags.isDeclared && !it.flags.isStatic }.map { expose(it.reference) }

public fun TypeEntry.matchingConstructors(matches: (KFunction<*>, KType) -> Boolean): List<KFunction<*>>? {
    val details = constructorDetails
    if (!details.completeness.constructors) return null
    return details.functions.values.mapNotNull { fn ->
        if (!fn.flags.isConstructor || fn.visibility != KVisibility.PUBLIC) return@mapNotNull null
        (fn.reference as KFunction<*>).takeIf { matches(it, fn.signature) }
    }
}
