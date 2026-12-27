package io.heapy.reflekt.types

import io.heapy.reflekt.index.indexedEntry
import io.heapy.reflekt.metadata.ClassMetadata
import io.heapy.reflekt.metadata.immutableCopy
import kotlin.jvm.internal.Reflection
import kotlin.reflect.*

private fun KClass<*>.token(arguments: List<KTypeProjection>, nullable: Boolean): KType = when {
    nullable -> Reflection.nullableTypeOf(java, *arguments.toTypedArray())
    arguments.size == 1 -> Reflection.typeOf(java, arguments[0])
    arguments.size == 2 -> Reflection.typeOf(java, arguments[0], arguments[1])
    else -> Reflection.typeOf(java, *arguments.toTypedArray())
}

/** Both candidates share a KClass. A flexible or foreign type may match neither KType. */
internal fun KType.mutableProjection(owner: KClass<*>): Boolean? {
    val readOnly = owner.token(arguments, isMarkedNullable)
    return when (this) {
        readOnly -> false
        Reflection.mutableCollectionType(readOnly) -> true
        else -> null
    }
}

private fun KType.reproject(classifier: KClassifier, arguments: List<KTypeProjection>, nullable: Boolean): KType? {
    val type = projectType(classifier, arguments, nullable)
    if (classifier !is KClass<*> || classifier.mutableMarker() == null) return type
    return if (mutableProjection(classifier) ?: return null) Reflection.mutableCollectionType(type) else type
}

internal fun KType.asNullable(): KType? {
    if (isMarkedNullable) return this
    return reproject(classifier ?: return null, arguments, true)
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
    if (classifier is KClass<*>) {
        val arity = indexedEntry(classifier)?.details?.typeParameters?.size ?: unindexedArity(classifier.java)
        require(arguments.size == arity) {
            "$classifier expects $arity type arguments, got ${arguments.size}"
        }
        return classifier.token(arguments, nullable)
    }
    require(arguments.isEmpty())
    return if (nullable) Reflection.nullableTypeOf(classifier) else Reflection.typeOf(classifier)
}

internal fun KType.projectArguments(bindings: Map<KTypeParameter, KTypeProjection>): List<KTypeProjection>? =
    arguments.map { substitute(it, bindings) ?: return null }

private fun substitute(projection: KTypeProjection, arguments: Map<KTypeParameter, KTypeProjection>): KTypeProjection? {
    val type = projection.type ?: return projection
    val classifier = type.classifier ?: return null
    if (classifier is KTypeParameter) {
        val replacement = arguments[classifier] ?: return null
        val value = replacement.type ?: return KTypeProjection.STAR
        val variance = if (projection.variance == KVariance.INVARIANT) replacement.variance else projection.variance
        val result = if (type.isMarkedNullable) value.asNullable() ?: return null else value
        return KTypeProjection(variance, result)
    }
    if (type.arguments.isEmpty()) return projection
    val nested = type.projectArguments(arguments) ?: return null
    return KTypeProjection(projection.variance, type.reproject(classifier, nested, type.isMarkedNullable) ?: return null)
}

/** Generated literal queries supply the direct edges of a class excluded from the runtime index. */
public fun linkedSupertypes(direct: List<KType>, compiled: List<KType>): List<KType> =
    expandParents(direct, compiled) ?: compiled

public fun linkedSuperclasses(direct: List<KType>, compiled: List<KType>): List<KClass<*>> =
    linkedSupertypes(direct, compiled).classes()

private fun List<KType>.classes() = map { it.classifier as KClass<*> }

/** Follow installed direct edges in declaration order. Compiled closures only fill branches without metadata. */
internal fun expandParents(direct: List<KType>?, compiled: List<KType>?): List<KType>? {
    if (direct == null || direct.singleOrNull()?.classifier == Any::class) return direct ?: compiled
    // Keep declaration order. A compiled ancestor contributes to the result but may still need
    // expansion if an indexed sibling reaches it via a direct edge.
    val result = linkedMapOf<KType, Boolean>()
    if (!collectParents(direct, compiled, emptyMap(), result, null)) return null
    return java.util.Collections.unmodifiableList(ArrayList(result.keys))
}

private fun collectParents(
    direct: List<KType>, compiled: List<KType>?, bindings: Map<KTypeParameter, KTypeProjection>,
    result: MutableMap<KType, Boolean>, path: MutableSet<KClass<*>>?,
): Boolean {
    for (raw in direct) {
        val edge = raw.project(bindings) ?: return false
        val owner = edge.classifier as? KClass<*> ?: return false
        // A cyclic provider can change arguments on every visit. Only the active path is an error.
        if (path?.contains(owner) == true) return false
        if (result.put(edge, true) == true || owner == Any::class) continue
        val parent = indexedEntry(owner)?.details
        val expanded = if (parent == null) result.addCompiled(compiled, bindings, owner)
            else parent.appendParents(owner, edge, result, path)
        if (!expanded) return false
    }
    return true
}

private fun ClassMetadata.appendParents(
    owner: KClass<*>, edge: KType, result: MutableMap<KType, Boolean>, path: MutableSet<KClass<*>>?,
): Boolean {
    val next = typeParameters.orEmpty().bind(edge.arguments) ?: return false
    val edges = supertypes ?: return result.addCompiled(inheritedTypes, next)
    val root = edges.singleOrNull()
    if (root?.classifier == Any::class) {
        result[root] = true
        return true
    }
    val active = path ?: HashSet()
    active.add(owner)
    val complete = collectParents(edges, inheritedTypes, next, result, active)
    active.remove(owner)
    return complete
}

private fun MutableMap<KType, Boolean>.addCompiled(
    compiled: List<KType>?, bindings: Map<KTypeParameter, KTypeProjection>, owner: KClass<*>? = null,
): Boolean {
    for (edge in compiled ?: return false) {
        if (owner != null) {
            val ancestor = edge.classifier as? KClass<*> ?: return false
            if (!ancestor.java.isAssignableFrom(owner.java)) continue
        }
        val projected = edge.project(bindings) ?: return false
        if (projected !in this) this[projected] = false
    }
    return true
}

private fun KType.project(bindings: Map<KTypeParameter, KTypeProjection>): KType? =
    if (bindings.isEmpty()) this else substitute(KTypeProjection.invariant(this), bindings)?.type

internal fun List<KTypeParameter>.bind(arguments: List<KTypeProjection>): Map<KTypeParameter, KTypeProjection>? {
    if (size != arguments.size) return null
    return when (size) {
        0 -> emptyMap()
        1 -> java.util.Collections.singletonMap(this[0], arguments[0])
        else -> zip(arguments).toMap()
    }
}

public val ClassMetadata.allSuperclasses: List<KClass<*>>? get() =
    if (superclasses?.singleOrNull() == Any::class) superclasses
    else allSupertypes?.classes()?.immutableCopy() ?: inheritedClasses

public val ClassMetadata.allSupertypes: List<KType>? get() = expandParents(supertypes, inheritedTypes)
