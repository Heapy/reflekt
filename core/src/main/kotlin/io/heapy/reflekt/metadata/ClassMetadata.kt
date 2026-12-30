package io.heapy.reflekt.metadata

import io.heapy.reflekt.invocation.ParameterMetadata
import io.heapy.reflekt.invocation.DeferredAnnotations
import io.heapy.reflekt.invocation.ErasedParameter
import io.heapy.reflekt.invocation.fullReferences
import io.heapy.reflekt.invocation.GeneratedFunction
import io.heapy.reflekt.invocation.SharedFunction
import io.heapy.reflekt.invocation.erasedClass
import io.heapy.reflekt.invocation.sharedFunctionReference
import io.heapy.reflekt.invocation.sharedProperty
import io.heapy.reflekt.invocation.sharedReader
import io.heapy.reflekt.model.*
import java.lang.reflect.Array as JvmArray
import java.util.Collections
import java.util.StringTokenizer
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.FunctionBase
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.jvm.internal.MutablePropertyReference0Impl
import kotlin.jvm.internal.MutablePropertyReference1Impl
import kotlin.jvm.internal.MutablePropertyReference2Impl
import kotlin.jvm.internal.PropertyReference0Impl
import kotlin.jvm.internal.PropertyReference2Impl
import kotlin.jvm.internal.ClassReference
import kotlin.jvm.internal.KTypeBase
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

private object ClassFactory {
    val implementation = (Any::class as Any).javaClass
}

/** A user implementation can expose the same Java class and override every KClass property. */
@JvmSynthetic
public fun KClass<*>.isPlatformClass(): Boolean =
    this is ClassReference || (this as Any).javaClass === ClassFactory.implementation

/** Avoid initializing Full metadata for ordinary top-level names. Custom mirrors own their names. */
internal fun KClass<*>.qualifiedIndexName(): String? {
    if (this is ClassReference || !isPlatformClass()) return qualifiedName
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

internal const val MEMBER_GROUPS = COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES
internal const val NESTED_HEADERS_ONLY = 1 shl 11

internal class SignatureHeaders(val name: String, val property: Boolean, val types: List<KClass<*>>)

/** No references to the mutable registration state escape publication. */
public class ClassMetadata internal constructor(
    annotations: List<Annotation>?,
    public val superclasses: List<KClass<*>>?,
    @JvmSynthetic @JvmField internal val inheritedClasses: List<KClass<*>>?,
    public val supertypes: List<KType>?,
    @JvmSynthetic @JvmField internal val inheritedTypes: List<List<KType>>?,
    public val starProjectedType: KType?,
    public val typeParameters: List<KTypeParameter>?,
    nestedClasses: List<KClass<*>>?,
    public val sealedSubclasses: List<KClass<*>>?,
    companionObject: KClass<*>?,
    public val primaryConstructor: KFunction<*>?,
    @JvmSynthetic @JvmField internal val completeness: Int,
    @JvmSynthetic @JvmField internal val annotationDefaults: ((String) -> Any?)?,
    @JvmSynthetic @JvmField internal val annotationTypes: Map<KCallable<*>, Map<KClass<out Annotation>, List<String>>>?,
    @JvmSynthetic @JvmField internal val functions: Map<KCallable<*>, GeneratedFunction>,
    @JvmSynthetic @JvmField internal val setters: Map<KCallable<*>, GeneratedFunction>,
    @JvmSynthetic @JvmField internal val signatureHeaders: List<SignatureHeaders>? = null,
) {
    private val classAnnotations = annotations
    public val annotations: List<Annotation>? get() = DeferredAnnotations.materialize(classAnnotations)
    @JvmSynthetic @JvmField internal val nestedHeaders = nestedClasses
    @JvmSynthetic @JvmField internal val companionHeader = companionObject
    public val nestedClasses: List<KClass<*>>? get() = if (knows(NESTED_HEADERS_ONLY)) null else nestedHeaders
    public val companionObject: KClass<*>? get() = if (knowsCompanion) companionHeader else null

    // A null primary constructor or an empty collection can be definitive answers.
    public val knowsConstructors: Boolean get() = knows(COMPLETE_CONSTRUCTORS)
    public val knowsPrimary: Boolean get() = knows(COMPLETE_PRIMARY)
    internal val knowsCompanion get() = knows(COMPLETE_COMPANION)
    internal val knowsFunctions get() = knows(COMPLETE_FUNCTIONS)
    internal val knowsProperties get() = knows(COMPLETE_PROPERTIES)
    internal val knowsStatics get() = knows(COMPLETE_STATICS)
    internal val inheritableGroups: Int
        get() = completeness or (completeness ushr INHERITABLE_SHIFT and MEMBER_GROUPS)
    public val knowsMembers: Boolean get() = knowsFunctions && knowsProperties
    /** Complete local rows may still be replaced by a fallback in a different loader. */
    public val stableMembers: Boolean get() = knowsMembers && !knows(UNINDEXED_PARENT)
    internal fun covers(selection: ClassOperation, fallback: Boolean) =
        (!fallback || selection.declaredOnly) &&
            (!selection.functions || knowsFunctions || selection.declaredOnly && knows(COMPLETE_DECLARED_FUNCTIONS)) &&
            (!selection.properties || knowsProperties || selection.declaredOnly && knows(COMPLETE_DECLARED_PROPERTIES))

    private fun knows(mask: Int) = completeness and mask != 0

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
        if (type is DefinitelyNotNull || type is TypeReference || type is MissingType) return true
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
    arguments is MarkedList -> TypeReference(this, arguments, nullable)
    this is ClassReference || arguments.needsLocalType() ->
        TypeReference(this, arguments.immutableCopy(), nullable)
    nullable -> Reflection.nullableTypeOf(java, *arguments.toTypedArray())
    arguments.size == 1 -> Reflection.typeOf(java, arguments[0])
    arguments.size == 2 -> Reflection.typeOf(java, arguments[0], arguments[1])
    else -> Reflection.typeOf(java, *arguments.toTypedArray())
}

internal fun KClass<*>.projectedToken(
    nullable: Boolean, mutable: Boolean, redundant: IntArray, args: Array<out KTypeProjection>,
): KType {
    require(redundant.isNotEmpty())
    val positions = redundant.copyOf()
    for (i in positions.indices) {
        val index = positions[i]
        require(index in args.indices && (i == 0 || positions[i - 1] < index))
        require(args[index].variance == KVariance.IN || args[index].variance == KVariance.OUT)
    }
    val arguments = MarkedList(args.asList().immutableCopy(), emptyList(), positions)
    val token = TypeReference(this, arguments, nullable)
    return if (mutable) token.asMutable() else token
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

internal fun KType.reproject(classifier: KClassifier, arguments: List<KTypeProjection>, nullable: Boolean): KType? {
    val source = if (this is TypeReference) this.arguments as? MarkedList else null
    val type = classifier.token(source?.rebind(arguments.immutableCopy()) ?: arguments, nullable)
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

internal fun KType.hasTypeMarkers(): Boolean = hasTypeMarkers(includeDefinite = false)

internal fun KType.hasTypeMarkers(includeDefinite: Boolean): Boolean {
    if (this is DefinitelyNotNull) return includeDefinite || raw.hasTypeMarkers()
    if (this !is TypeReference) return false
    val slots = arguments
    if (slots is MarkedList<*>) return true
    for (slot in slots) if (slot.type?.hasTypeMarkers(includeDefinite) == true) return true
    return false
}

internal fun KType.isDefinite(parameter: KTypeParameter): Boolean {
    if (this is DefinitelyNotNull) return true
    if (isMarkedNullable) return false
    val raw = Reflection.typeOf(parameter)
    // Full can use different implementations for a declaration and a factory
    // token. An unrelated KType can have identity equality even for plain T.
    return (javaClass == raw.javaClass || this is KTypeBase && raw is KTypeBase) && this != raw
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

private typealias Projections = Map<KTypeParameter, KTypeProjection>

internal fun KType.projectArguments(bindings: Projections): List<KTypeProjection>? = projectArguments(bindings, null)

private fun KType.projectArguments(bindings: Projections, owner: Projections?): List<KTypeProjection>? {
    val source = arguments
    val result = ArrayList<KTypeProjection>(source.size)
    for (projection in source) result.add(substitute(projection, bindings, owner) ?: return null)
    return result
}

// A projected array needs the boxed JVM component class as well as a new argument.
private fun KClassifier.projectArray(source: KType, arguments: List<KTypeProjection>, owner: Projections?): KClassifier {
    if (this !is KClass<*> || java.componentType?.isPrimitive != false) return this
    val arg = arguments.single()
    // Reading a fresh method parameter's bounds installs Any? permanently in the stdlib.
    // Follow the original bounds through the parent substitution until all are assigned.
    val element = if (owner == null) null else source.arguments.single().type
    val component = when {
        arg.variance == KVariance.IN || arg.type == null -> null
        element?.classifier is KTypeParameter -> element.erasedClass(owner)
        else -> arg.type?.erasedClass()
    }?.kotlin?.javaObjectType ?: Any::class.java
    if (java.componentType == component) return this
    return JvmArray.newInstance(component, 0).javaClass.kotlin
}

private fun substitute(projection: KTypeProjection, arguments: Projections, owner: Projections?): KTypeProjection? {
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
    val nested = type.projectArguments(arguments, owner) ?: return null
    val key = classifier.projectArray(type, nested, owner)
    val result = type.reproject(key, nested, type.isMarkedNullable) ?: return null
    return KTypeProjection(projection.variance, if (type is DefinitelyNotNull) DefinitelyNotNull(result) else result)
}

internal fun KType.project(bindings: Projections): KType? = project(bindings, null)

internal fun KType.project(bindings: Projections, owner: Projections?): KType? =
    if (bindings.isEmpty()) this else substitute(KTypeProjection.invariant(this), bindings, owner)?.type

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

internal fun CallableReference.forOwner(type: KClass<*>): KCallable<*> = when (this) {
    // A contextual property uses an arity-zero key. The row carries its actual call slots.
    is MutablePropertyReference0Impl -> MutablePropertyReference0Impl(type, name, signature)
    is PropertyReference0Impl -> PropertyReference0Impl(type, name, signature)
    is MutablePropertyReference1Impl -> InheritedVariable(type.java, this)
    is KProperty1<*, *> -> sharedProperty(type, name, signature, sharedReader(this) ?: this)
    is MutablePropertyReference2Impl -> InheritedMutableExtension(type.java, this)
    is PropertyReference2Impl -> InheritedExtension(type.java, this)
    is Function1<*, *> -> sharedFunctionReference(type, name, signature, 1)
    is Function2<*, *, *> -> sharedFunctionReference(type, name, signature, 2)
    else -> FunctionReferenceImpl((this as FunctionBase<*>).arity, type.java, name, signature, 0)
}

// A val and a var can have exactly the same getter descriptor.
internal fun KCallable<*>.matchingKey(previous: KCallable<*>?): KCallable<*> =
    if (previous != null && (previous is KMutableProperty<*>) == (this is KMutableProperty<*>)) previous else this
