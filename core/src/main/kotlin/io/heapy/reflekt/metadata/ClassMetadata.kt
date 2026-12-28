package io.heapy.reflekt.metadata

import io.heapy.reflekt.invocation.ParameterMetadata
import io.heapy.reflekt.invocation.ErasedParameter
import io.heapy.reflekt.invocation.fullReferences
import io.heapy.reflekt.invocation.GeneratedFunction
import io.heapy.reflekt.invocation.SharedFunction
import io.heapy.reflekt.invocation.erasedClass
import io.heapy.reflekt.model.*
import java.util.Collections
import java.util.StringTokenizer
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.ClassReference
import kotlin.jvm.internal.Reflection
import kotlin.jvm.internal.ReflectionFactory
import kotlin.jvm.internal.TypeReference
import kotlin.jvm.internal.markers.*
import kotlin.reflect.*

internal fun <T> List<T>.immutableCopy(): List<T> = when (size) {
    0 -> emptyList()
    1 -> listOf(first())
    else -> Collections.unmodifiableList(ArrayList(this))
}

/** Avoid initializing Full metadata for ordinary top-level names. Custom mirrors own their names. */
internal fun KClass<*>.qualifiedIndexName(): String? {
    if (this is ClassReference || (this as Any).javaClass !== (Any::class as Any).javaClass) return qualifiedName
    val type = java
    // A JVM binary name is already usable only if the stdlib agrees with it.
    // Keep primitives, mapped, nested and anonymous classes on their mirror's own path.
    val name = type.name
    return if (!type.isPrimitive && ClassReference.getClassQualifiedName(type) == name) name else qualifiedName
}

// Skip empty segments without loading the Kotlin line parser for every JVM application.
internal fun String.qualifiedNames(): List<String> {
    if (isEmpty()) return emptyList()
    val tokens = StringTokenizer(this, "\r\n")
    return when (val size = tokens.countTokens()) {
        0 -> emptyList()
        1 -> listOf(tokens.nextToken())
        else -> Collections.unmodifiableList(List(size) { tokens.nextToken() })
    }
}

/** No references to the mutable registration state escape publication. */
public class ClassMetadata internal constructor(
    public val annotations: List<Annotation>?,
    public val superclasses: List<KClass<*>>?,
    @JvmSynthetic @JvmField internal val inheritedClasses: List<KClass<*>>?,
    public val supertypes: List<KType>?,
    @JvmSynthetic @JvmField internal val inheritedTypes: List<List<KType>>?,
    public val starProjectedType: KType?,
    public val typeParameters: List<KTypeParameter>?,
    public val nestedClasses: List<KClass<*>>?,
    public val sealedSubclasses: List<KClass<*>>?,
    public val companionObject: KClass<*>?,
    public val primaryConstructor: KFunction<*>?,
    public val completeness: Completeness,
    @JvmSynthetic @JvmField internal val annotationDefaults: ((String) -> Any?)?,
    @JvmSynthetic @JvmField internal val annotationTypes: Map<KCallable<*>, Map<KClass<out Annotation>, List<String>>>?,
    @JvmSynthetic @JvmField internal val functions: Map<KCallable<*>, GeneratedFunction>,
    @JvmSynthetic @JvmField internal val setters: Map<KCallable<*>, GeneratedFunction>,
) {
    // A provider can retain a handle across retries. Only a winning snapshot owns its invokers.
    internal fun linkShared(): ClassMetadata {
        for (fn in functions.values) (fn.reference as? SharedFunction)?.link(fn)
        return this
    }
}

internal fun <K, V> Map<K, V>.snapshot(): Map<K, V> = when (size) {
    0 -> emptyMap()
    1 -> entries.first().let { Collections.singletonMap(it.key, it.value) }
    else -> Collections.unmodifiableMap(LinkedHashMap(this))
}

internal fun <K, V, R> Map<K, V>.snapshot(transform: (V) -> R): Map<K, R> = when (size) {
    0 -> emptyMap()
    1 -> entries.first().let { Collections.singletonMap(it.key, transform(it.value)) }
    else -> {
        val copy = LinkedHashMap<K, R>(size, 1f)
        for (entry in entries) copy[entry.key] = transform(entry.value)
        Collections.unmodifiableMap(copy)
    }
}

// Shared handles can be linked only after publication has selected a winner.
internal fun buildMetadata(initialize: MetadataBuilder.() -> Unit): ClassMetadata =
    MetadataBuilder().apply(initialize).build()

// Full accepts foreign projections but cannot compare them with its own internal type markers.
private fun List<KTypeProjection>.needsLocalType(): Boolean {
    for (argument in this) {
        val type = argument.type
        if (type is DefinitelyNotNull || type is TypeReference) return true
    }
    return false
}

/** Reproject validated metadata without re-entering the index while a class table is being built. */
internal fun KClassifier.token(arguments: List<KTypeProjection>, nullable: Boolean): KType = when {
    this !is KClass<*> -> {
        require(arguments.isEmpty())
        if (nullable) Reflection.nullableTypeOf(this) else Reflection.typeOf(this)
    }
    // The stdlib factory can expose a writable array as the argument list, even for all-star types.
    this is ClassReference || arguments.needsLocalType() ->
        TypeReference(this, arguments.immutableCopy(), nullable)
    nullable -> Reflection.nullableTypeOf(java, *arguments.toTypedArray())
    arguments.size == 1 -> Reflection.typeOf(java, arguments[0])
    arguments.size == 2 -> Reflection.typeOf(java, arguments[0], arguments[1])
    else -> Reflection.typeOf(java, *arguments.toTypedArray())
}

/** Both candidates share a KClass. A flexible or foreign type may match neither KType. */
internal fun KType.asMutable(): KType =
    if (this is TypeReference) ReflectionFactory().mutableCollectionType(this)
    else Reflection.mutableCollectionType(this)

internal fun KType.mutableProjection(owner: KClass<*>): Boolean? {
    if (this is DefinitelyNotNull) return raw.mutableProjection(owner)
    val readOnly = owner.token(arguments, isMarkedNullable)
    return when (this) {
        readOnly -> false
        readOnly.asMutable() -> true
        else -> null
    }
}

// Only replace stdlib literals we can reproduce exactly. Full and platform types own their shape.
internal fun KType.freezeProjection(): KType {
    if (this !is TypeReference || arguments.isEmpty() || classifier !is ClassReference) return this
    val copy = reproject(classifier, arguments, isMarkedNullable) ?: return this
    return if (this == copy) copy else this
}

private fun KType.reproject(classifier: KClassifier, arguments: List<KTypeProjection>, nullable: Boolean): KType? {
    if (this is TypeReference) {
        val source = this.arguments
        if (source is MarkedList)
            return TypeReference(classifier, MarkedList(arguments.immutableCopy(), source.annotations), nullable)
    }
    val type = classifier.token(arguments, nullable)
    if (classifier !is KClass<*> || classifier.mutableMarker() == null) return type
    return if (mutableProjection(classifier) ?: return null) type.asMutable() else type
}

// Both Nothing and java.lang.Void have the same KClass on JVM. Only the former is a bottom type.
internal fun KType.isBottom(): Boolean =
    if (this is DefinitelyNotNull) raw.isBottom()
    else this == Reflection.nothingType(if (isMarkedNullable) typeOf<Void?>() else typeOf<Void>())

// A plain T may admit null even when its use site lacks a question mark.
// Substitution keeps the intersection for equality, even for an already non-null concrete type.
internal class DefinitelyNotNull(val raw: KType) : KType by raw {
    override fun equals(other: Any?) = other is DefinitelyNotNull && raw == other.raw
    override fun hashCode() = raw.hashCode()
    override fun toString() = (classifier as? KTypeParameter)?.let { it.name + " & Any" } ?: raw.toString()
}

/** Materialize a marked edge for a literal whose owner can be outside the index. */
public fun declaredParent(owner: KClass<*>, create: (MetadataBuilder) -> KType): KType {
    val type = create(MetadataBuilder())
    if (fullReferences) for (parent in owner.supertypes) if (parent.classifier == type.classifier) return parent
    return type
}

/** Declared type-use markers are carried by generated tokens. Leave foreign type implementations untouched. */
@JvmSynthetic
public fun KAnnotatedElement.annotationSource(): KAnnotatedElement {
    val type = if (this is DefinitelyNotNull) raw else this
    return if (type is TypeReference) type.arguments as? MarkedList<*> ?: type else type
}

internal fun KType.hasReceiverType(): Boolean {
    if (this is DefinitelyNotNull) return raw.hasReceiverType()
    if (this !is TypeReference) return false
    val slots = arguments
    if (slots is MarkedList<*>) return true
    for (slot in slots) if (slot.type?.hasReceiverType() == true) return true
    return false
}

internal fun KType.isDefinite(parameter: KTypeParameter): Boolean {
    if (this is DefinitelyNotNull) return true
    if (isMarkedNullable) return false
    val raw = Reflection.typeOf(parameter)
    // An unrelated implementation can have identity equality even for an ordinary use of T.
    return javaClass == raw.javaClass && this != raw
}

private fun KType.withoutNull(): KType? {
    val key = classifier ?: return null
    if (this is DefinitelyNotNull) return this
    val raw = when {
        !isMarkedNullable -> this
        key == Nothing::class && isBottom() -> Reflection.nothingType(typeOf<Void>())
        else -> reproject(key, arguments, false) ?: return null
    }
    return DefinitelyNotNull(raw)
}

internal fun KType.asNullable(): KType? {
    if (isMarkedNullable) return this
    if (classifier == Nothing::class && isBottom()) return Reflection.nothingType(typeOf<Void?>())
    return reproject(classifier ?: return null, arguments, true)
}

internal fun KType.projectArguments(bindings: Map<KTypeParameter, KTypeProjection>): List<KTypeProjection>? {
    val source = arguments
    val result = ArrayList<KTypeProjection>(source.size)
    for (projection in source) result.add(substitute(projection, bindings) ?: return null)
    return result
}

private fun substitute(projection: KTypeProjection, arguments: Map<KTypeParameter, KTypeProjection>): KTypeProjection? {
    val type = projection.type ?: return projection
    val classifier = type.classifier ?: return null
    if (classifier is KTypeParameter) {
        val replacement = arguments[classifier] ?: return null
        val value = replacement.type ?: return KTypeProjection.STAR
        val variance = if (projection.variance == KVariance.INVARIANT) replacement.variance else projection.variance
        val result = when {
            type.isMarkedNullable -> value.asNullable()
            type.isDefinite(classifier) -> value.withoutNull()
            else -> value
        } ?: return null
        return KTypeProjection(variance, result)
    }
    if (type.arguments.isEmpty()) return projection
    val nested = type.projectArguments(arguments) ?: return null
    val result = type.reproject(classifier, nested, type.isMarkedNullable) ?: return null
    return KTypeProjection(projection.variance, if (type is DefinitelyNotNull) DefinitelyNotNull(result) else result)
}

internal fun KType.project(bindings: Map<KTypeParameter, KTypeProjection>): KType? =
    if (bindings.isEmpty()) this else substitute(KTypeProjection.invariant(this), bindings)?.type

internal fun List<KTypeParameter>.bind(arguments: List<KTypeProjection>): Map<KTypeParameter, KTypeProjection>? {
    if (size != arguments.size) return null
    return when (size) {
        0 -> emptyMap()
        1 -> java.util.Collections.singletonMap(this[0], arguments[0])
        else -> zip(arguments).toMap()
    }
}

internal fun KClass<*>.mutableMarker(): Class<*>? = when (java) {
    List::class.java -> KMutableList::class.java
    Set::class.java -> KMutableSet::class.java
    Map::class.java -> KMutableMap::class.java
    Map.Entry::class.java -> KMutableMap.Entry::class.java
    Collection::class.java -> KMutableCollection::class.java
    Iterable::class.java -> KMutableIterable::class.java
    Iterator::class.java -> KMutableIterator::class.java
    ListIterator::class.java -> KMutableListIterator::class.java
    else -> null
}

// A Kotlin declaration hides matching source signatures. For inherited intersections Full 2.5
// uses JVM method names and resolves equal properties in supertype order, not file row order.
internal fun overriddenKey(
    first: GeneratedFunction, next: GeneratedFunction, linked: Set<KCallable<*>>,
): KCallable<*>? {
    val a = first.reference
    val b = next.reference
    if (first.isDeclared) return b
    val jvm = KotlinVersion.CURRENT.isAtLeast(2, 5)
    if (jvm && a is KFunction<*>) {
        val left = (a as CallableReference).signature
        val right = (b as CallableReference).signature
        if (!left.regionMatches(0, right, 0, left.lastIndexOf('(') + 1)) return null
    }
    if (next.narrowerThan(first)) return a
    if (jvm && a is KProperty<*> && !first.narrowerThan(next)) {
        for (key in linked) {
            if (key == a) break
            if (key == b) return a
        }
    }
    return b
}

// JVM signatures include return types. Kotlin overload resolution compares projected inputs.
internal fun GeneratedFunction.narrowerThan(other: GeneratedFunction): Boolean {
    val first = returnType.classifier as? KClass<*> ?: return false
    val second = other.returnType.classifier as? KClass<*> ?: return true
    return first != second && second.javaObjectType.isAssignableFrom(first.javaObjectType)
}

/** Bind each inherited signature against the concrete parent edge, including type-use markers. */
internal fun GeneratedFunction.inherit(
    key: KCallable<*>, child: KType, arguments: Map<KTypeParameter, KTypeProjection>,
): GeneratedFunction? {
    var method = emptyList<KTypeParameter>()
    val bindings = if (typeParameters.isEmpty()) arguments else HashMap(arguments).apply {
        val currentParameters = ArrayList<KTypeParameter>(typeParameters.size)
        // Declare every projected parameter before translating any recursive bounds.
        for (old in typeParameters) {
            val current = Reflection.typeParameter(key, old.name, old.variance, old.isReified)
            currentParameters.add(current)
            put(old, KTypeProjection.invariant(Reflection.typeOf(current)))
        }
        for (i in currentParameters.indices) {
            val old = typeParameters[i].upperBounds
            val bounds = Array(old.size) { old[it].project(this) ?: return null }
            Reflection.setUpperBounds(currentParameters[i], *bounds)
        }
        method = currentParameters.immutableCopy()
    }
    val inputs = ArrayList<KParameter>(parameters.size)
    val types = ArrayList<KTypeProjection>(parameters.size + 1)
    for (input in parameters) {
        val slot = input as ParameterMetadata
        val type = if (input.index == 0) child else slot.token.project(bindings) ?: return null
        val erased = if (slot.token != type) slot.erasedClass() else null
        val modifiers = if (input.index != 0 && type.hasReceiverType())
            slot.bits or PARAMETER_MARKED_TYPE else slot.bits
        val original = input as? ErasedParameter
        inputs.add(ErasedParameter(slot.index, slot.name, type, modifiers, slot.metadata, key, isSetter,
            original?.direct ?: erased, original?.defaults ?: erased))
        types.add(KTypeProjection.invariant(type))
    }
    val result = signature.arguments.last().type?.project(bindings) ?: return null
    types.add(KTypeProjection.invariant(result))
    val signature = (signature.classifier as KClass<*>).token(types, false)
    val inherited = bits and FUNCTION_DECLARED.inv()
    val bits = if (result.hasReceiverType()) inherited or FUNCTION_MARKED_RETURN else inherited
    return GeneratedFunction(key, signature, bits, metadata,
        method, body, inputs.immutableCopy(), getterAnnotations, delegate)
}

internal fun GeneratedFunction.overrides(parent: GeneratedFunction, owner: List<KTypeParameter>): Boolean {
    if (name != parent.name || (reference is KProperty<*>) != (parent.reference is KProperty<*>)) return false
    if (parameters.size != parent.parameters.size || isSuspend != parent.isSuspend) return false
    if (typeParameters.size != parent.typeParameters.size) return false
    val binding = if (typeParameters.isEmpty()) emptyMap() else HashMap<KTypeParameter, KTypeProjection>().apply {
        // Both views are already projected onto this owner. Only callable parameters change identity.
        for (parameter in owner) put(parameter, KTypeProjection.invariant(Reflection.typeOf(parameter)))
        for (i in typeParameters.indices) put(parent.typeParameters[i], KTypeProjection.invariant(Reflection.typeOf(typeParameters[i])))
    }
    for (i in typeParameters.indices) {
        val left = typeParameters[i].upperBounds
        val right = parent.typeParameters[i].upperBounds
        if (left.size != right.size) return false
        for (bound in right) if (bound.project(binding) !in left) return false
    }
    return sameInputs(parent, binding)
}

private fun GeneratedFunction.sameInputs(parent: GeneratedFunction, binding: Map<KTypeParameter, KTypeProjection>): Boolean {
    for (index in parameters.indices) {
        val own = parameters[index] as ParameterMetadata
        val other = parent.parameters[index] as ParameterMetadata
        if (own.kind != other.kind) return false
        if (own.type != other.type && own.type != other.type.project(binding)) return false
    }
    return true
}
