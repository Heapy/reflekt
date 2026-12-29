package io.heapy.reflekt.types.graph

import io.heapy.reflekt.metadata.*
import java.util.IdentityHashMap
import kotlin.jvm.internal.Reflection
import kotlin.jvm.internal.markers.KMappedMarker
import kotlin.reflect.*

// One query can reach the same ordered pair in both directions at every invariant nesting level.
// A null entry is on the current stack. Only conclusive answers survive a branch.
private typealias Visiting = MutableMap<Pair<KType, KType>, Boolean?>

private fun KClass<*>.forwardsArgumentsTo(target: KClass<*>, arrays: Boolean): Boolean =
    this == target || arrays || hasDirectArguments() && target.hasDirectArguments()

private fun List<KTypeProjection>.starProjected(): Boolean {
    if (isEmpty()) return true
    for (projection in this) if (projection.type != null) return false
    return true
}

private fun KType.writable(owner: KClass<*>, marker: Class<*>): Boolean? {
    if (owner.mutableMarker() != null) return mutableProjection(owner)
    // JVM implementations without Kotlin collection markers are Java platform types.
    return !KMappedMarker::class.java.isAssignableFrom(owner.java) || marker.isAssignableFrom(owner.java)
}

// Only these known implementations forward every argument in order. Other declarations need their index.
private fun KClass<*>.hasDirectArguments() = mutableMarker() != null || isJavaContainer() ||
    java in kotlinViews || java in kotlinWritable

private val kotlinViews = setOf<Class<*>>(
    AbstractList::class.java, AbstractSet::class.java, AbstractCollection::class.java, AbstractMap::class.java,
)
private val kotlinWritable = setOf<Class<*>>(
    AbstractMutableList::class.java, AbstractMutableSet::class.java, AbstractMutableCollection::class.java,
    AbstractMutableMap::class.java, ArrayDeque::class.java,
)

private fun KClass<*>.isJavaContainer() = java in javaContainers || java in enhancedContainers

// Kotlin enhances these Java declarations with an additional precise MutableList<E>, MutableMap<K, V>, etc.
private val enhancedContainers = setOf<Class<*>>(
    ArrayList::class.java, java.util.LinkedList::class.java,
    HashSet::class.java, LinkedHashSet::class.java, java.util.TreeSet::class.java,
    HashMap::class.java, LinkedHashMap::class.java, java.util.TreeMap::class.java,
    java.util.concurrent.ConcurrentHashMap::class.java,
)

private val javaContainers = setOf<Class<*>>(
    java.util.AbstractCollection::class.java, java.util.AbstractList::class.java, java.util.AbstractSequentialList::class.java,
    java.util.AbstractMap::class.java, java.util.AbstractSet::class.java,
    java.util.ArrayDeque::class.java, java.util.Vector::class.java,
    java.util.AbstractMap.SimpleEntry::class.java, java.util.AbstractMap.SimpleImmutableEntry::class.java,
)

// Star and out projections accept only Nothing. Java supertypes can make this bound flexible.
private val writeBottom: KType = Reflection.nothingType(typeOf<Void>())

/** Kotlin's mapped declarations omit interfaces added to their JVM counterparts after Java 8. */
internal fun mappedSubclass(source: KClass<*>, target: KClass<*>): Boolean {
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

// A linking pass and a public query see different sets of published classes.
internal typealias TypeLookup = (KClass<*>) -> ClassMetadata?

context(_: TypeLookup)
internal fun resolveSubtype(type: KType, other: KType): Boolean? =
    subtype(type, other, HashMap())

// Null denotes a relation for which we have insufficient metadata. Preserve the platform operation.
context(_: TypeLookup)
private fun subtype(from: KType, to: KType, visiting: Visiting): Boolean? {
    if (from == to) return true
    if (from.isMarkedNullable && !to.isMarkedNullable) return false
    val source = from.classifier ?: return null
    val target = to.classifier ?: return null
    if (source == Nothing::class && from.isBottom()) return true
    val key = from to to
    if (visiting.containsKey(key)) return visiting[key]
    visiting[key] = null
    val result = when {
        source is KTypeParameter -> parameterSubtype(source, from, target, to, visiting)
        // No concrete non-bottom type is below every choice of an unknown non-null parameter.
        target is KTypeParameter && to.isDefinite(target) -> false
        source is KClass<*> && target is KClass<*> -> classSubtype(source, from, target, to, visiting)
        else -> null
    }
    if (result == null) visiting.remove(key) else visiting[key] = result
    return result
}

context(_: TypeLookup)
private fun parameterSubtype(
    source: KTypeParameter, from: KType, target: KClassifier, to: KType, visiting: Visiting,
): Boolean? {
    if (source == target) {
        if (!to.isDefinite(source) || from.isDefinite(source)) return true
        // Every admissible substitution already satisfies the intersection when T has a non-null bound.
        return boundsMatch(source.upperBounds, typeOf<Any>(), visiting)
    }
    // Non-null values of T satisfy U precisely when all values of T satisfy U?.
    val expected = if (from.isDefinite(source)) to.asNullable() ?: return null else to
    return boundsMatch(source.upperBounds, expected, visiting)
}

context(_: TypeLookup)
private fun boundsMatch(bounds: List<KType>, expected: KType, visiting: Visiting): Boolean? {
    var result: Boolean? = false
    for (bound in bounds) {
        val match = subtype(bound, expected, visiting)
        if (match == true) return true
        if (match == null) result = null
    }
    return result
}

context(_: TypeLookup)
private fun classSubtype(source: KClass<*>, from: KType, target: KClass<*>, to: KType, visiting: Visiting): Boolean? {
    if (target == Nothing::class && to.isBottom()) return false
    // JVM array classes include their component type. Kotlin subtyping uses the projection instead.
    val arrays = source.java.isArray && target.java.isArray && from.arguments.size == 1 && to.arguments.size == 1
    if (!arrays && !mappedSubclass(source, target)) return false
    return projectedSubtype(source, from, target, to, arrays, visiting)
}

context(_: TypeLookup)
private fun projectedSubtype(
    source: KClass<*>, from: KType, target: KClass<*>, to: KType, arrays: Boolean, visiting: Visiting,
): Boolean? {
    val marker = target.mutableMarker()
    val mutable = marker != null && (to.mutableProjection(target) ?: return null)
    if (mutable && !(from.writable(source, marker) ?: return null)) return false
    if (marker == null && source == target && from.arguments == to.arguments) return true
    if (to.arguments.starProjected()) return true
    val writable = arrays || mutable
    if (source.forwardsArgumentsTo(target, arrays))
        return projectionsMatch(target, from.arguments, to.arguments, writable, visiting,
            javaSource = if (source.isJavaContainer()) source else null)
    return inheritedMatch(source, from.arguments, target, to.arguments, writable, visiting)
}

context(_: TypeLookup)
private fun projectionsMatch(
    target: KClass<*>, actual: List<KTypeProjection>, expectedTypes: List<KTypeProjection>, writable: Boolean, visiting: Visiting,
    javaSource: KClass<*>?,
): Boolean? {
    if (actual.size != expectedTypes.size) return null
    var result: Boolean? = true
    for ((i, wanted) in expectedTypes.withIndex()) {
        val expected = wanted.type ?: continue
        val declaration = target.declaredVariance(i, actual.lastIndex, writable)
        val variance = when {
            wanted.variance == KVariance.INVARIANT -> declaration
            declaration != null && declaration != KVariance.INVARIANT && wanted.variance != declaration -> return false
            else -> wanted.variance
        }
        // A missing declaration cannot conceal a disjoint sibling projection.
        val accepts = variance?.let { projectionMatches(actual[i], target, i, it, expected, visiting,
            javaSource, declaration != null) }
        if (accepts == false) return false
        if (accepts == null) result = null
    }
    return result
}

context(lookup: TypeLookup)
private fun inheritedMatch(
    source: KClass<*>, arguments: List<KTypeProjection>, target: KClass<*>,
    expected: List<KTypeProjection>, writable: Boolean, visiting: Visiting,
): Boolean? {
    // Kotlin's primitive and String declarations inherit Comparable<Self>, even at nullable use sites.
    if (target == Comparable::class && arguments.isEmpty() && (source == String::class || source.javaPrimitiveType != null)) {
        val self = KTypeProjection.invariant(source.token(emptyList(), nullable = false))
        return projectionsMatch(target, listOf(self), expected, writable, visiting, null)
    }
    val facts = lookup(source) ?: return null
    val bindings = facts.typeParameters?.bind(arguments) ?: return null
    var found = false
    var result: Boolean? = false
    // Replacing a dependency can leave two different projections of the same ancestor in a frozen child.
    for (parent in allSupertypes(facts) ?: return null) {
        if (parent.classifier != target) continue
        found = true
        val actual = parent.projectArguments(bindings)
        val match = if (actual == null) null else projectionsMatch(target, actual, expected, writable, visiting, null)
        if (match == true) return true
        if (match == null) result = null
    }
    return if (found) result else null
}

context(_: TypeLookup)
private fun KClass<*>.declaredVariance(index: Int, last: Int, writable: Boolean): KVariance? {
    val type = java
    return when {
        // The mutable variants of these interfaces still only produce elements.
        type == Iterable::class.java || type == Iterator::class.java -> KVariance.OUT
        writable || isJavaContainer() || type in kotlinWritable -> KVariance.INVARIANT
        type == Map::class.java || type == AbstractMap::class.java -> if (index == 1) KVariance.OUT else KVariance.INVARIANT
        type in kotlinViews || mutableMarker() != null -> KVariance.OUT
        type == Sequence::class.java || type == Pair::class.java || type == Triple::class.java -> KVariance.OUT
        type == Comparable::class.java -> KVariance.IN
        qualifiedName == "kotlin.Function$last" -> if (index == last) KVariance.OUT else KVariance.IN
        else -> parameter(index)?.variance
    }
}

context(_: TypeLookup)
private fun projectionMatches(
    given: KTypeProjection, target: KClass<*>, index: Int, variance: KVariance, expected: KType, visiting: Visiting,
    javaSource: KClass<*>?, declarationKnown: Boolean,
): Boolean? {
    val platform = javaSource != null
    if (variance == KVariance.OUT) return given.readableAs(target, index, expected, visiting, platform, declarationKnown)
    val lower = if (given.variance == KVariance.OUT) null else given.type
    val value = (lower ?: writeBottom).writeBound(javaSource, target, expected) ?: return null
    val writes = subtype(expected, value, visiting)
    if (writes == false || variance == KVariance.IN) return writes
    // Invariance requires both directions. Either bound can reject an otherwise unknown relation.
    val reads = given.readableAs(target, index, expected, visiting, platform, declarationKnown)
    return if (writes == null && reads != false) null else reads
}

private fun KType.writeBound(javaSource: KClass<*>?, target: KClass<*>, expected: KType): KType? {
    // In a Java supertype such as AbstractList<E!>, reading keeps E but writing accepts E?.
    if (javaSource == null || javaSource == target || !expected.isMarkedNullable) return this
    if (javaSource.java in enhancedContainers && target.mutableMarker() != null) return this
    return asNullable()
}

context(_: TypeLookup)
private fun KTypeProjection.readableAs(
    target: KClass<*>, index: Int, expected: KType, visiting: Visiting, platform: Boolean, declarationKnown: Boolean,
): Boolean? {
    val value = type
    if (value != null && variance != KVariance.IN) {
        val direct = subtype(value, expected, visiting)
        if (direct != false || !platform || variance != KVariance.OUT) return direct
        // A captured Java out T reads as T & Any!. Check T <: Expected? to keep nested nullability.
        return subtype(value, expected.asNullable() ?: return null, visiting)
    }
    // The upper bound of a captured Java argument is Any!, whereas Kotlin defaults to Any?.
    if (platform) return subtype(typeOf<Any>(), expected, visiting)
    val bounds = target.parameter(index)?.upperBounds
    if (bounds != null) return boundsMatch(bounds, expected, visiting)
    // The built-in declarations above default to Any?. An unknown declaration can have a tighter bound.
    val top = subtype(typeOf<Any?>(), expected, visiting)
    return if (declarationKnown || top == true) top else null
}

context(lookup: TypeLookup)
private fun KClass<*>.parameter(index: Int): KTypeParameter? =
    lookup(this)?.typeParameters?.getOrNull(index)

context(_: TypeLookup)
internal fun allSupertypes(owner: ClassMetadata) = expandParents(owner.supertypes, owner.inheritedTypes)

/** Follow installed direct edges in declaration order. Compiled closures only fill branches without metadata. */
context(_: TypeLookup)
internal fun expandParents(direct: List<KType>?, compiled: List<List<KType>>?): List<KType>? {
    if (direct?.singleOrNull()?.classifier == Any::class) return direct
    // Keep declaration order. A compiled ancestor contributes to the result but may still need
    // expansion if an indexed sibling reaches it via a direct edge.
    val result = linkedMapOf<KType, Boolean>()
    if (!collectParents(direct, compiled, emptyMap(), result, null)) return null
    return java.util.Collections.unmodifiableList(ArrayList(result.keys))
}

context(lookup: TypeLookup)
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
        val parent = lookup(owner)
        val expanded = if (parent == null) result.addCompiled(branch, bindings, owner)
            else parent.appendParents(owner, edge, result, path)
        if (!expanded) return false
    }
    return true
}

context(_: TypeLookup)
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

// Full visits types before their children and only asks for a classifier on the first visit.
// Keep the iterators live so a later sibling cannot run before an earlier parent's getters.
context(lookup: TypeLookup)
internal fun expandCustomParents(source: KClass<*>): List<KType>? {
    val result = linkedMapOf<KType, Boolean>()
    val stack = ArrayDeque<Pair<KClass<*>, Iterator<KType>>>()
    val active = IdentityHashMap<KClass<*>, Boolean>()
    stack.addLast(source to source.supertypes.iterator())
    while (stack.isNotEmpty()) {
        val (owner, edges) = stack.last()
        if (!edges.hasNext()) {
            stack.removeLast()
            active.remove(owner)
            continue
        }
        val edge = edges.next()
        if (result.put(edge, true) == true) continue
        val parent = edge.classifier as? KClass<*> ?: return null
        if (!parent.isPlatformClass()) {
            // A cycle can manufacture a fresh KType at every step. Never hash a custom class.
            if (active.put(parent, true) != null) return null
            val parents = parent.projectedParents(edge) ?: return null
            stack.addLast(parent to parents.iterator())
        } else if (parent == Any::class) {
            if (edge.arguments.isNotEmpty()) return null
        } else {
            val metadata = lookup(parent) ?: return null
            if (!metadata.appendParents(parent, edge, result, null)) return null
        }
    }
    return result.keys.toList()
}

private fun KClass<*>.projectedParents(edge: KType): List<KType>? {
    val parents = supertypes
    val arguments = edge.arguments
    if (arguments.isEmpty()) return parents
    val bindings = typeParameters.bind(arguments) ?: return null
    return parents.map { it.project(bindings) ?: return null }
}
