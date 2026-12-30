package io.heapy.reflekt.metadata

import io.heapy.reflekt.model.*
import io.heapy.reflekt.invocation.*
import kotlin.jvm.internal.*
import kotlin.reflect.*

// Reflection's vararg overload stores an Arrays.asList for multiple bounds. Java callers
// can replace its elements. Install a frozen list on the same variable used by typeOf.
internal object VariableBounds {
    fun install(parameter: KTypeParameter, bounds: Array<out KType>) {
        if (bounds.size == 1) return Reflection.setUpperBounds(parameter, bounds[0])
        if (bounds.isEmpty()) return Reflection.setUpperBounds(parameter)
        val snapshot = bounds.asList().immutableCopy()
        if (parameter is TypeParameterReference) {
            parameter.setUpperBounds(snapshot)
        } else {
            // Full's classifier participates in native type equality.
            try {
                parameter.javaClass.getMethod("setUpperBounds", List::class.java).invoke(parameter, snapshot)
            } catch (_: IllegalAccessException) {
                // On the module path the public setter is in a package exported only
                // to stdlib. Full can invoke its own callable without opening the module.
                FunctionReferenceImpl(2, parameter.javaClass, "setUpperBounds", "setUpperBounds(Ljava/util/List;)V", 0)
                    .call(parameter, snapshot)
            } catch (_: NoSuchMethodException) {
                Reflection.setUpperBounds(parameter, *bounds)
            }
        }
    }
}

/** The generated provider owns this builder only while registering one metadata table. */
public class MetadataBuilder internal constructor(private val jvmDispatch: Boolean) {
    internal constructor() : this(false)

    private var finished = false
    // One active declaration per builder. Every retained list is copied before these slots are reused.
    private var committing = false
    private fun checkNotCommitting() = check(!committing) { "Cannot modify a callable while committing it" }

    private var current: KCallable<*>? = null
        get() {
            checkNotCommitting()
            return field
        }
    private lateinit var callableType: KType
    private lateinit var body: (Arguments) -> Any?
    private var callableBits = 0
    private var callableAnnotations: List<Annotation>? = null
    private var annotationGroup: MemberAnnotations? = null
    private var getterAnnotations: List<Annotation>? = emptyList()
    private var delegate: ((Arguments) -> Any?)? = null
    private var callableParameters: List<KTypeParameter> = emptyList()
    private val inputs = ArrayList<ParameterMetadata>(2)
    private var inputReaders: MutableList<DeferredAnnotations>? = null
    @JvmSynthetic @JvmField internal var annotationTypes: MutableMap<KCallable<*>, MutableMap<KClass<out Annotation>, List<String>>>? = null
    @JvmSynthetic @JvmField internal var bridges: MutableMap<KCallable<*>, Pair<GeneratedFunction, GeneratedFunction?>>? = null
    @JvmSynthetic @JvmField internal var contributors: MutableMap<KCallable<*>, IntArray>? = null
    @JvmSynthetic @JvmField internal var valueArguments: MutableMap<KClass<*>, ValueArgument>? = null
    @JvmSynthetic @JvmField internal val functions = mutableMapOf<KCallable<*>, GeneratedFunction>()
    @JvmSynthetic @JvmField internal val setters = mutableMapOf<KCallable<*>, GeneratedFunction>()
    private var annotationDefaults: ((String) -> Any?)? = null
    private var annotations: List<Annotation>? = null
    private var superclasses: List<KClass<*>>? = null
    private var allSuperclasses: List<KClass<*>>? = null
    private var supertypes: List<KType>? = null
    // A program using only plainClass can discard the parent linker after shrinking.
    private var explicitParents = false
    private var allSupertypes: List<List<KType>>? = null
    private var starProjectedType: KType? = null
    @JvmSynthetic @JvmField internal var typeParameters: List<KTypeParameter>? = null
    private var nestedClasses: List<KClass<*>>? = null
    private var signatureHeaders: MutableList<SignatureHeaders>? = null
    private var sealedSubclasses: List<KClass<*>>? = null
    private var companionObject: KClass<*>? = null
    private var primaryConstructor: KFunction<*>? = null
    private var completeness = 0
    internal val declaredMembers get() = completeness ushr DECLARED_SHIFT and MEMBER_GROUPS

    /** Equivalent to the individual stores for a non-generic class extending only Any. */
    public fun plainClass(type: KClass<*>): Unit {
        annotations(emptyList())
        typeParameters(emptyList())
        starProjectedType(Reflection.typeOf(type.java))
        supertypes = listOf(typeOf<Any>())
        explicitParents = false
        allSupertypes = null
        superclasses = listOf(Any::class)
        allSuperclasses = null
        nestedClasses(emptyList())
        sealedSubclasses(emptyList())
        companionObject(null)
    }

    public fun annotationDefaults(read: (String) -> Any?) { annotationDefaults = read }
    private fun annotationReaders(): MemberAnnotations {
        check(!finished)
        return annotationGroup ?: MemberAnnotations().also { annotationGroup = it }
    }

    public fun fieldAnnotations(read: () -> List<Annotation>) {
        annotationReaders().field(read)
    }

    public fun deferredAnnotations(
        grouped: Boolean, constructor: Boolean, read: () -> List<Annotation>,
    ): List<Annotation> {
        return annotationReaders().add(grouped, constructor) { read().immutableCopy() }
    }

    public fun annotations(value: List<Annotation>) { annotations = value }

    // A descriptor accessor can resolve a member without reading the owner's
    // annotations. Keep the class reader out of all method and constructor scans.
    public fun deferredClassAnnotations(read: () -> List<Annotation>) {
        check(!finished)
        annotations = DeferredAnnotations(null) { read().immutableCopy() }
    }
    public fun superclasses(value: List<KClass<*>>) { superclasses = value }
    public fun allSuperclasses(value: List<KClass<*>>) { allSuperclasses = value }

    /** Supply a boxed JVM zero only if a linked, non-null value parameter receives null. */
    public fun valueArgument(type: KClass<*>, unboxesNullable: Boolean, zero: () -> Any) {
        if (valueArguments == null) valueArguments = mutableMapOf()
        valueArguments!![type] = ValueArgument(unboxesNullable, zero)
    }

    public fun supertypes(value: List<KType>) {
        supertypes = value.immutableCopy()
        explicitParents = true
        allSupertypes = null
    }
    /** Each branch starts with its direct parent and preserves that parent's own traversal order. */
    public fun allSupertypes(value: List<List<KType>>) {
        val copy = ArrayList<List<KType>>(value.size)
        val direct = ArrayList<KType>(value.size)
        for (branch in value) {
            val path = branch.immutableCopy()
            direct.add(path.first())
            copy.add(path)
        }
        allSupertypes = java.util.Collections.unmodifiableList(copy)
        supertypes = java.util.Collections.unmodifiableList(direct)
        explicitParents = true
    }
    public fun starProjectedType(value: KType) { starProjectedType = value.freezeProjection() }
    public fun typeParameters(value: List<KTypeParameter>) { typeParameters = value.immutableCopy() }
    public fun nestedClasses(value: List<KClass<*>>) { nestedClasses = value }

    /** A descriptor lookup resolves all overloads of a name in declaration order. */
    public fun signatureHeaders(name: String, property: Boolean, types: List<KClass<*>>) {
        check(!finished)
        val groups = signatureHeaders ?: mutableListOf<SignatureHeaders>().also { signatureHeaders = it }
        groups.add(SignatureHeaders(name, property, types.immutableCopy()))
    }

    // Preserve the compiler's declaration order without claiming an accessible
    // nested class list. Only companionObject() can publish a companion.
    public fun nestedClassHeaders(value: List<KClass<*>>, companion: KClass<*>?) {
        nestedClasses = value
        companionObject = companion
        complete(NESTED_HEADERS_ONLY)
    }

    public fun sealedSubclasses(value: List<KClass<*>>) { sealedSubclasses = value }
    public fun companionObject(value: KClass<*>?) {
        companionObject = value
        complete(COMPLETE_COMPANION)
    }

    public fun complete(mask: Int) {
        completeness = completeness or mask
    }

    /** Downgrade a frozen claim when a replacement parent no longer covers that group. */
    @JvmSynthetic internal fun restrictMembers(available: Int) {
        val missing = MEMBER_GROUPS and available.inv()
        val local = (completeness and missing) shl DECLARED_SHIFT
        val kept = completeness and (missing or (missing shl INHERITABLE_SHIFT)).inv()
        completeness = kept or local or (available and UNINDEXED_PARENT)
    }

    private val declaredTypes = mutableListOf<KTypeParameter>()
    private val methodParameters = mutableListOf<KTypeParameter>()

    public fun declare(owner: Any, name: String, variance: KVariance) {
        checkNotCommitting()
        val parameter = Reflection.typeParameter(owner, name, variance, false)
        if (owner is KClass<*>) {
            declaredTypes += parameter
            typeParameters = declaredTypes
        } else methodParameters += parameter
    }

    private fun typeParameter(index: Int) = if (index < declaredTypes.size) declaredTypes[index]
        else methodParameters[index - declaredTypes.size]

    public fun bounds(index: Int, vararg bounds: KType) {
        check(!finished)
        checkNotCommitting()
        VariableBounds.install(typeParameter(index), bounds)
    }

    public fun definiteParameterType(index: Int): KType = DefinitelyNotNull(parameterType(index, false))

    public fun parameterType(index: Int, nullable: Boolean): KType {
        val parameter = typeParameter(index)
        return if (nullable) Reflection.nullableTypeOf(parameter) else Reflection.typeOf(parameter)
    }

    public fun classType(type: KClass<*>, nullable: Boolean, mutable: Boolean, vararg args: KTypeProjection): KType {
        val token = type.token(args.asList(), nullable)
        return if (mutable) token.asMutable() else token
    }

    /** Zero-based positions whose use-site projection repeats the declared Kotlin variance. */
    public fun projectedClassType(
        type: KClass<*>, nullable: Boolean, mutable: Boolean, redundant: IntArray, vararg args: KTypeProjection,
    ): KType {
        require(redundant.isNotEmpty())
        val positions = redundant.copyOf()
        for (i in positions.indices) {
            val index = positions[i]
            require(index in args.indices && (i == 0 || positions[i - 1] < index))
            require(args[index].variance == KVariance.IN || args[index].variance == KVariance.OUT)
        }
        val arguments = MarkedList(args.asList().immutableCopy(), emptyList(), positions)
        val token = TypeReference(type, arguments, nullable)
        return if (mutable) token.asMutable() else token
    }

    public fun extensionType(type: KType, marker: ExtensionFunctionType): KType =
        TypeReference(requireNotNull(type.classifier), MarkedList(type.arguments, listOf(marker)), type.isMarkedNullable)

    public fun projection(variance: KVariance?, type: KType?): KTypeProjection =
        if (variance == null && type == null) KTypeProjection.STAR else KTypeProjection(variance, type)

    public fun add(
        reference: KCallable<*>, signature: KType, flags: Int, annotations: List<Annotation>?,
        invoke: (Arguments) -> Any?,
    ) {
        finishCallable()
        if (flags and FUNCTION_PAIR_BODY != 0) {
            require(reference is SharedFunction && invoke is PairInvoker)
            require(flags and (FUNCTION_SETTER or FUNCTION_CHECKED_BODY or FUNCTION_DELEGATED_DEFAULTS) == 0)
        }
        current = reference
        callableType = signature
        // Full parameter keys expose native intersections. Give the return
        // type the same representation, including nested uses of T & Any.
        callableBits = if (fullReferences && signature is TypeReference &&
            signature.arguments.lastOrNull()?.type?.hasTypeMarkers(includeDefinite = true) == true
        ) flags or FUNCTION_MARKED_RETURN else flags
        callableAnnotations = annotations
        // A constructor exposes the declaring class's parameters, including their recursive bounds.
        val parameters = if (flags and FUNCTION_CONSTRUCTOR != 0) typeParameters.orEmpty() else methodParameters
        callableParameters = parameters.immutableCopy()
        body = invoke
        methodParameters.clear()
    }

    /** Direct superclass and interface positions contributing to the current fake override. */
    public fun inheritedFrom(vararg positions: Int) {
        val table = contributors ?: mutableMapOf<KCallable<*>, IntArray>().also { contributors = it }
        table[checkNotNull(current)] = positions.copyOf()
    }

    /** Register marker names even for annotation classes outside the generated index. */
    public fun annotationType(type: KClass<out Annotation>?, metaAnnotations: String) {
        val reference = checkNotNull(current)
        if (annotationTypes == null) annotationTypes = mutableMapOf()
        val types = annotationTypes!!.getOrPut(reference) { mutableMapOf() }
        if (type != null) types[type] = metaAnnotations.qualifiedNames()
    }

    @JvmSynthetic internal fun finishCallable() {
        check(!finished) { "A metadata builder may only be published once" }
        val reference = current ?: return
        writing { commit(reference) }
    }

    // Both parameter capture and final publication can reenter through provider callbacks.
    // Read current first so a nested writer fails before changing the pending declaration.
    private inline fun writing(action: () -> Unit) {
        committing = true
        try {
            action()
        } finally {
            committing = false
        }
    }

    private fun List<Annotation>.annotationSnapshot(): List<Annotation> =
        if (this is DeferredAnnotations) this else immutableCopy()

    private fun commit(reference: KCallable<*>) {
        // A static setter consults the property's @JvmStatic marker, even
        // when the setter itself has no annotations. The getter is registered first.
        val peer = if (callableBits and FUNCTION_SETTER != 0 && callableBits and FUNCTION_CALL_ANNOTATIONS != 0)
            functions[reference]?.metadata else getterAnnotations?.annotationSnapshot()
        val headers = if (callableBits and FUNCTION_CALL_HEADERS == 0) null else CallerHeaders(
            callableType, callableBits and FUNCTION_CONSTRUCTOR != 0, inputs.firstOrNull()?.kind == KParameter.Kind.INSTANCE,
            jvmDispatch,
        )
        val method = if (callableBits and FUNCTION_CALL_ANNOTATIONS != 0 && reference !is KProperty<*>)
            (callableAnnotations as? DeferredAnnotations)?.takeIf { it.independent } else null
        val parameters = MemberAnnotations.snapshotParameters(inputs, callableBits, inputReaders, method, headers)
        val variables = DescriptorSignature.variables(callableParameters, callableType, callableBits, jvmDispatch,
            !typeParameters.isNullOrEmpty(), reference is KProperty<*>)
        val function = GeneratedFunction(reference, callableType, callableBits, callableAnnotations?.annotationSnapshot(),
            variables, body, parameters, peer, delegate, headers)
        val table = if (function.isSetter) setters else functions
        annotationGroup?.register(function, inputs)
        table[function.reference] = function
        if (function.isPrimary) {
            primaryConstructor = function.reference as KFunction<*>
            complete(COMPLETE_PRIMARY)
        }
        inputs.clear()
        inputReaders = null
        current = null
        callableAnnotations = null
        getterAnnotations = emptyList()
        delegate = null
    }

    internal fun build(): ClassMetadata {
        finishCallable()
        finished = true
        annotationGroup?.close()
        return ClassMetadata(
            annotations = annotations?.annotationSnapshot(),
            superclasses = superclasses?.immutableCopy(),
            inheritedClasses = allSuperclasses?.immutableCopy(),
            supertypes = supertypes,
            inheritedTypes = allSupertypes,
            starProjectedType = starProjectedType,
            typeParameters = frozenParameters(),
            nestedClasses = nestedClasses?.immutableCopy(),
            sealedSubclasses = sealedSubclasses?.immutableCopy(),
            companionObject = companionObject,
            primaryConstructor = primaryConstructor,
            completeness = completeness,
            annotationDefaults = annotationDefaults,
            annotationTypes = annotationTypes?.snapshot { it.snapshot() },
            functions = functions.snapshot { function ->
                val key = function.reference
                // Reject malformed pairs before any handle is linked or a lazy snapshot is selected.
                if (key is SharedFunction && function.body is PairInvoker)
                    require(key.arity == 2 && function.parameterCount == 2 && !function.isSuspend)
                function
            },
            setters = setters.snapshot(),
            signatureHeaders = signatureHeaders?.immutableCopy(),
        )
    }

    private fun signature(result: KType, first: KType?, second: KType?): KType {
        val output = KTypeProjection.invariant(result)
        if (first == null) return Reflection.typeOf(Function0::class.java, output)
        val input = KTypeProjection.invariant(first)
        if (second == null) return Reflection.typeOf(Function1::class.java, input, output)
        return Reflection.typeOf(Function2::class.java, input, KTypeProjection.invariant(second), output)
    }

    /** Preserve each type token while sharing projection and empty annotation construction. */
    public fun addPlain(
        reference: KCallable<*>, flags: Int, result: KType, first: KType?, second: KType?,
        invoke: (Arguments) -> Any?,
    ): Unit = add(reference, signature(result, first, second), flags, emptyList(), invoke)

    /** Only read-only properties carry a separate typed reader. */
    public fun addShared(
        reference: KCallable<*>, flags: Int, result: KType, first: KType?, second: KType?,
    ) {
        val read = requireNotNull(sharedReader(reference))
        addPlain(reference, flags, result, first, second) { read(it[0]) }
    }

    public fun plainParameter(name: String?, flags: Int): Unit = parameter(name, flags, emptyList())

    public fun addAnyMethod(owner: KClass<*>, name: String, flags: Int): Unit {
        val receiver = Reflection.typeOf(owner.java)
        val type = when (name) {
            "equals" -> signature(typeOf<Boolean>(), receiver, typeOf<Any?>())
            "hashCode" -> signature(typeOf<Int>(), receiver, null)
            "toString" -> signature(typeOf<String>(), receiver, null)
            else -> error("Unknown Any method $name")
        }
        inherited(name, type, flags)
        plainParameter(null, PARAMETER_INSTANCE or PARAMETER_ANY_ERASURE)
        if (name == "equals") plainParameter("other", PARAMETER_VALUE)
    }

    internal fun inherited(name: String, signature: KType, flags: Int) {
        val owner = signature.arguments.first().type!!.classifier as KClass<*>
        when (name) {
            "equals" -> {
                val fn = sharedFunctionReference(owner, name, "equals(Ljava/lang/Object;)Z", 2)
                add(fn, signature, flags, emptyList()) { it[0]!!.equals(it[1]) }
            }
            "hashCode" -> {
                val fn = sharedFunctionReference(owner, name, "hashCode()I", 1)
                add(fn, signature, flags, emptyList()) { it[0]!!.hashCode() }
            }
            "toString" -> {
                val fn = sharedFunctionReference(owner, name, "toString()Ljava/lang/String;", 1)
                add(fn, signature, flags, emptyList()) { it[0]!!.toString() }
            }
            else -> error("Unknown inherited method $name")
        }
    }

    public fun getterAnnotations(values: List<Annotation>?) {
        requireNotNull(current)
        getterAnnotations = values
    }

    public fun delegate(read: (Arguments) -> Any?) {
        requireNotNull(current)
        delegate = read
    }

    public fun parameter(name: String?, flags: Int, annotations: List<Annotation>?): Unit =
        erasedParameter(name, flags, annotations, null, null)

    public fun erasedParameter(
        name: String?, flags: Int, annotations: List<Annotation>?, direct: KClass<*>?, defaults: KClass<*>?,
    ) {
        val reference = requireNotNull(current)
        writing {
            val index = inputs.size
            val type = requireNotNull(callableType.arguments[index].type)
            val metadata = annotations?.annotationSnapshot()
            val setter = callableBits and FUNCTION_SETTER != 0
            val input = if (direct == null && defaults == null)
                ParameterMetadata(index, name, type, flags, metadata, reference, setter)
            else ErasedParameter(index, name, type, flags, metadata, reference, setter,
                direct?.javaObjectType, defaults?.javaObjectType)
            if (metadata is DeferredAnnotations && metadata.independent) {
                val readers = inputReaders ?: mutableListOf<DeferredAnnotations>().also { inputReaders = it }
                readers.add(metadata)
            }
            if (flags and PARAMETER_UNBOXES_VALUE != 0) callableBits = callableBits or GeneratedFunction.UNBOXES_VALUES
            inputs += input
        }
    }

    // A parent callback can resolve this owner recursively. Freeze the same parameter list for
    // projected signatures and publication before any dependency code can observe it.
    private fun frozenParameters(): List<KTypeParameter>? {
        if (typeParameters === declaredTypes) typeParameters = declaredTypes.immutableCopy()
        return typeParameters
    }

    // Only recursive projections need a view. Keep it independent of the member maps under construction.
    private var header: ClassMetadata? = null
    @JvmSynthetic internal fun typeFacts(): ClassMetadata =
        header ?: ClassMetadata(null, null, null, supertypes, allSupertypes, null, typeParameters,
            null, null, null, null, 0, null, null, emptyMap(), emptyMap()).also { header = it }

    @JvmSynthetic internal fun parentEdges(modifiers: ClassModifiers): List<KType>? {
        val linked = modifiers.has(CLASS_LINK_MEMBERS)
        if (!linked && declaredMembers == 0) return null
        val edges = supertypes
        if (edges == null) {
            if (linked) restrictMembers(UNINDEXED_PARENT)
            return null
        }
        val link = explicitParents
        finishCallable()
        frozenParameters()
        return if (link) edges else null
    }

    @JvmSynthetic internal fun publishFor(owner: KClass<*>): ClassMetadata {
        // Keep the structural tokens during linking. Full must expose its own KTypes for symmetric equality.
        if (fullReferences && supertypes?.any { it.hasTypeMarkers() } == true) supertypes = owner.supertypes
        return build()
    }
}
