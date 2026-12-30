package io.heapy.reflekt.types

import io.heapy.reflekt.index.indexedEntry
import io.heapy.reflekt.index.prepareSubclass
import io.heapy.reflekt.metadata.*
import io.heapy.reflekt.types.graph.*
import io.heapy.reflekt.types.graph.resolveSubtype as subtype
import kotlin.jvm.internal.ClassReference
import kotlin.jvm.internal.TypeReference
import kotlin.reflect.*

private val installed: TypeLookup = { indexedEntry(it)?.details }

public fun resolveSubtype(type: KType, other: KType): Boolean? =
    with(installed) { subtype(type, other) }

public fun isKotlinSubclass(source: KClass<*>, target: KClass<*>): Boolean {
    if (!source.isPlatformClass()) return source == target || followsParents(source, target)
    if (!target.isPlatformClass()) return false
    if (source != target) indexedEntry(source)?.prepareSubclass(target)
    return mappedSubclass(source, target)
}

// Full visits direct parents in declaration order. After a match it still compares pending
// siblings, but never asks for their parents. Equality and the getters can run user code.
private fun followsParents(source: KClass<*>, target: KClass<*>): Boolean {
    val seen = HashSet<KClass<*>>()
    val pending = ArrayDeque<KClass<*>>()
    pending.addLast(source)
    var matched = false
    while (pending.isNotEmpty()) {
        val next = pending.removeLast()
        if (!seen.add(next)) continue
        if (next == target) matched = true
        if (matched) continue
        if (next.isPlatformClass()) {
            matched = target.isPlatformClass() && mappedSubclass(next, target)
        } else {
            val parents = next.supertypes.mapNotNull { it.classifier as? KClass<*> }
            for (index in parents.indices.reversed()) pending.addLast(parents[index])
        }
    }
    return matched
}

// Unindexed JVM signatures include the type parameters of a non-static owner's enclosing classes.
private fun unindexedArity(type: Class<*>): Int {
    val component = type.componentType
    if (component != null) return if (component.isPrimitive) 0 else 1
    val own = type.typeParameters.size
    val parent = type.declaringClass
    return if (parent == null || java.lang.reflect.Modifier.isStatic(type.modifiers)) own
    else own + unindexedArity(parent)
}

public fun projectType(classifier: KClassifier, arguments: List<KTypeProjection>, nullable: Boolean): KType {
    val custom = classifier is KClass<*> && !classifier.isPlatformClass()
    val declared = when {
        classifier !is KClass<*> -> 0
        custom -> classifier.typeParameters.size
        else -> indexedEntry(classifier)?.details?.typeParameters?.size ?: unindexedArity(classifier.java)
    }
    val supplied = arguments.size
    require(declared == supplied) { "Class declares $declared type parameters, but $supplied were provided." }
    // The source declaration's markers belong to its type, not to a new use of the same slots.
    val slots = arguments.immutableCopy()
    if (custom || classifier is ClassReference) return TypeReference(classifier, slots, nullable)
    return classifier.token(slots, nullable)
}

/** Generated literal queries supply the direct edges of a class excluded from the runtime index. */
public fun linkedSupertypes(compiled: List<List<KType>>): List<KType> =
    with(installed) { expandParents(null, compiled) } ?: compiled.flatten().distinct()

public fun linkedSuperclasses(compiled: List<List<KType>>): List<KClass<*>> =
    linkedSupertypes(compiled).classes()

/** A custom mirror supplies its own direct edges. Platform ancestors still use the installed index. */
@JvmSynthetic
public fun customSupertypes(type: KClass<*>): List<KType>? =
    with(installed) { expandCustomParents(type) }

private fun List<KType>.classes(): List<KClass<*>> {
    val classes = ArrayList<KClass<*>>(size)
    for (type in this) classes.add(type.classifier as KClass<*>)
    return java.util.Collections.unmodifiableList(classes)
}

public val ClassMetadata.allSuperclasses: List<KClass<*>>? get() =
    if (superclasses?.singleOrNull() == Any::class) superclasses
    else allSupertypes?.classes() ?: inheritedClasses

public val ClassMetadata.allSupertypes: List<KType>? get() = with(installed) { allSupertypes(this@allSupertypes) }
