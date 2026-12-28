package io.heapy.reflekt.types

import io.heapy.reflekt.index.indexedEntry
import io.heapy.reflekt.metadata.*
import kotlin.reflect.*

/** Kotlin's mapped declarations omit interfaces added to their JVM counterparts after Java 8. */
public fun isKotlinSubclass(source: KClass<*>, target: KClass<*>): Boolean {
    if (target.java.isArray) return source == target
    val child = source.javaObjectType
    val base = target.javaObjectType
    if (!base.isAssignableFrom(child)) return false
    // Refer to newer JDK interfaces by name so these calls also link on Android.
    return when (base.name) {
        "java.lang.constant.Constable", "java.lang.constant.ConstantDesc" ->
            child != String::class.java && source.javaPrimitiveType == null &&
                child.reaches(base, Enum::class.java)
        "java.util.SequencedCollection" -> child.reaches(base, List::class.java)
        else -> true
    }
}

// A declaration can still implement the interface directly or via an independent parent such as Deque.
private fun Class<*>.reaches(base: Class<*>, mapped: Class<*>): Boolean {
    if (this == mapped) return false
    if (!mapped.isAssignableFrom(this)) return base.isAssignableFrom(this)
    for (parent in interfaces) if (parent.reaches(base, mapped)) return true
    return superclass?.reaches(base, mapped) == true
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
    }
    return classifier.token(arguments, nullable)
}

/** Generated literal queries supply the direct edges of a class excluded from the runtime index. */
public fun linkedSupertypes(compiled: List<List<KType>>): List<KType> =
    expandParents(null, compiled) ?: compiled.flatten().distinct()

public fun linkedSuperclasses(compiled: List<List<KType>>): List<KClass<*>> =
    linkedSupertypes(compiled).classes()

private fun List<KType>.classes(): List<KClass<*>> {
    val classes = ArrayList<KClass<*>>(size)
    for (type in this) classes.add(type.classifier as KClass<*>)
    return java.util.Collections.unmodifiableList(classes)
}

/** Follow installed direct edges in declaration order. Compiled closures only fill branches without metadata. */
private fun expandParents(direct: List<KType>?, compiled: List<List<KType>>?): List<KType>? {
    if (direct?.singleOrNull()?.classifier == Any::class) return direct
    // Keep declaration order. A compiled ancestor contributes to the result but may still need
    // expansion if an indexed sibling reaches it via a direct edge.
    val result = linkedMapOf<KType, Boolean>()
    if (!collectParents(direct, compiled, emptyMap(), result, null)) return null
    return java.util.Collections.unmodifiableList(ArrayList(result.keys))
}

private fun collectParents(
    direct: List<KType>?, compiled: List<List<KType>>?, bindings: Map<KTypeParameter, KTypeProjection>,
    result: MutableMap<KType, Boolean>, path: MutableSet<KClass<*>>?,
): Boolean {
    val size = (direct ?: compiled ?: return false).size
    for (index in 0 until size) {
        val branch = compiled?.get(index)
        val raw = if (direct != null) direct[index] else branch?.firstOrNull() ?: return false
        val edge = raw.project(bindings) ?: return false
        val owner = edge.classifier as? KClass<*> ?: return false
        // A cyclic provider can change arguments on every visit. Only the active path is an error.
        if (path?.contains(owner) == true) return false
        if (result.put(edge, true) == true || owner == Any::class) continue
        val parent = indexedEntry(owner)?.details
        val expanded = if (parent == null) result.addCompiled(branch, bindings, owner)
            else parent.appendParents(owner, edge, result, path)
        if (!expanded) return false
    }
    return true
}

private fun ClassMetadata.appendParents(
    owner: KClass<*>, edge: KType, result: MutableMap<KType, Boolean>, path: MutableSet<KClass<*>>?,
): Boolean {
    val next = typeParameters.orEmpty().bind(edge.arguments) ?: return false
    val edges = supertypes ?: return false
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
    compiled: List<KType>?, bindings: Map<KTypeParameter, KTypeProjection>, owner: KClass<*>,
): Boolean {
    if (compiled == null) return false
    for (i in 1 until compiled.size) {
        val edge = compiled[i]
        val ancestor = edge.classifier as? KClass<*> ?: return false
        if (!ancestor.java.isAssignableFrom(owner.java)) continue
        val projected = edge.project(bindings) ?: return false
        if (projected !in this) this[projected] = false
    }
    return true
}

public val ClassMetadata.allSuperclasses: List<KClass<*>>? get() =
    if (superclasses?.singleOrNull() == Any::class) superclasses
    else allSupertypes?.classes() ?: inheritedClasses

public val ClassMetadata.allSupertypes: List<KType>? get() = expandParents(supertypes, inheritedTypes)
