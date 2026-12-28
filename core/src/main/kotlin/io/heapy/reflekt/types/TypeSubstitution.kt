package io.heapy.reflekt.types

import io.heapy.reflekt.index.indexedEntry
import io.heapy.reflekt.metadata.*
import io.heapy.reflekt.types.graph.*
import io.heapy.reflekt.types.graph.resolveSubtype as subtype
import kotlin.reflect.*

private val installed: TypeLookup = { indexedEntry(it)?.details }

public fun resolveSubtype(type: KType, other: KType): Boolean? =
    with(installed) { subtype(type, other) }

public fun isKotlinSubclass(source: KClass<*>, target: KClass<*>): Boolean =
    mappedSubclass(source, target)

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
    if (classifier is KClass<*>) {
        val arity = indexedEntry(classifier)?.details?.typeParameters?.size ?: unindexedArity(classifier.java)
        require(arguments.size == arity) {
            "$classifier expects $arity type arguments, got ${arguments.size}"
        }
    }
    return classifier.token(arguments, nullable)
}

/** Generated literal queries supply the direct edges of a class excluded from the runtime index. */
public fun linkedSupertypes(compiled: List<List<KType>>): List<KType> =
    with(installed) { expandParents(null, compiled) } ?: compiled.flatten().distinct()

public fun linkedSuperclasses(compiled: List<List<KType>>): List<KClass<*>> =
    linkedSupertypes(compiled).classes()

private fun List<KType>.classes(): List<KClass<*>> {
    val classes = ArrayList<KClass<*>>(size)
    for (type in this) classes.add(type.classifier as KClass<*>)
    return java.util.Collections.unmodifiableList(classes)
}

public val ClassMetadata.allSuperclasses: List<KClass<*>>? get() =
    if (superclasses?.singleOrNull() == Any::class) superclasses
    else allSupertypes?.classes() ?: inheritedClasses

public val ClassMetadata.allSupertypes: List<KType>? get() = with(installed) { allSupertypes(this@allSupertypes) }
