package io.heapy.reflekt.metadata

import io.heapy.reflekt.model.*
import io.heapy.reflekt.invocation.*
import kotlin.jvm.internal.*
import kotlin.reflect.*

/** The generated provider owns this builder only while registering one metadata table. */
public class MetadataBuilder internal constructor() {
    private var finished = false
    // One active declaration per builder. Every retained list is copied before these slots are reused.
    private var current: KCallable<*>? = null
    private lateinit var callableType: KType
    private lateinit var body: (Arguments) -> Any?
    private var modifiers = FunctionModifiers(0)
    private var callableAnnotations: List<Annotation>? = null
    private var getterAnnotations: List<Annotation>? = emptyList()
    private var delegate: ((Arguments) -> Any?)? = null
    private var callableParameters: List<KTypeParameter> = emptyList()
    private val inputs = ArrayList<KParameter>(2)
    private var annotationTypes: MutableMap<KCallable<*>, MutableMap<KClass<out Annotation>, List<String>>>? = null
    private val functions = mutableMapOf<KCallable<*>, GeneratedFunction>()
    private val setters = mutableMapOf<KCallable<*>, GeneratedFunction>()
    private var annotationDefaults: ((String) -> Any?)? = null
    private var annotations: List<Annotation>? = null
    private var superclasses: List<KClass<*>>? = null
    private var allSuperclasses: List<KClass<*>>? = null
    private var supertypes: List<KType>? = null
    private var allSupertypes: List<KType>? = null
    private var starProjectedType: KType? = null
    private var typeParameters: List<KTypeParameter>? = null
    private var nestedClasses: List<KClass<*>>? = null
    private var sealedSubclasses: List<KClass<*>>? = null
    private var companionObject: KClass<*>? = null
    private var primaryConstructor: KFunction<*>? = null
    private var completeness = Completeness()

    /** Equivalent to the individual stores for a non-generic class extending only Any. */
    public fun plainClass(type: KClass<*>): Unit {
        annotations(emptyList())
        typeParameters(emptyList())
        starProjectedType(Reflection.typeOf(type.java))
        val root = listOf(typeOf<Any>())
        supertypes(root)
        allSupertypes(root)
        val classes = listOf(Any::class)
        superclasses(classes)
        allSuperclasses(classes)
        nestedClasses(emptyList())
        sealedSubclasses(emptyList())
        companionObject(null)
    }

    public fun annotationDefaults(read: (String) -> Any?) { annotationDefaults = read }
    public fun annotations(value: List<Annotation>) { annotations = value }
    public fun superclasses(value: List<KClass<*>>) { superclasses = value }
    public fun allSuperclasses(value: List<KClass<*>>) { allSuperclasses = value }
    public fun supertypes(value: List<KType>) { supertypes = value }
    public fun allSupertypes(value: List<KType>) { allSupertypes = value }
    public fun starProjectedType(value: KType) { starProjectedType = value }
    public fun typeParameters(value: List<KTypeParameter>) { typeParameters = value }
    public fun nestedClasses(value: List<KClass<*>>) { nestedClasses = value }
    public fun sealedSubclasses(value: List<KClass<*>>) { sealedSubclasses = value }
    public fun companionObject(value: KClass<*>?) {
        companionObject = value
        complete(COMPLETE_COMPANION)
    }

    public fun complete(mask: Int) {
        completeness = Completeness(completeness.bits or mask)
    }

    private val declaredTypes = mutableListOf<KTypeParameter>()
    private val methodParameters = mutableListOf<KTypeParameter>()

    public fun declare(owner: Any, name: String, variance: KVariance) {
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
        Reflection.setUpperBounds(typeParameter(index), *bounds)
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

    public fun extensionType(type: KType, marker: ExtensionFunctionType): KType =
        if (type is TypeReference) TypeReference(type.classifier,
            MarkedList(type.arguments, listOf(marker)), type.isMarkedNullable)
        else type

    public fun projection(variance: KVariance?, type: KType?): KTypeProjection =
        if (variance == null && type == null) KTypeProjection.STAR else KTypeProjection(variance, type)

    public fun add(
        reference: KCallable<*>, signature: KType, flags: Int, annotations: List<Annotation>?,
        invoke: (Arguments) -> Any?,
    ) {
        finishCallable()
        current = reference
        callableType = signature
        modifiers = FunctionModifiers(flags)
        callableAnnotations = annotations
        callableParameters = methodParameters.immutableCopy()
        body = invoke
        methodParameters.clear()
    }

    /** Register marker names even for annotation classes outside the generated index. */
    public fun annotationType(type: KClass<out Annotation>?, metaAnnotations: String) {
        val reference = checkNotNull(current)
        if (annotationTypes == null) annotationTypes = mutableMapOf()
        val types = annotationTypes!!.getOrPut(reference) { mutableMapOf() }
        if (type != null) types[type] = metaAnnotations.qualifiedNames()
    }

    private fun finishCallable() {
        check(!finished) { "A metadata builder may only be published once" }
        val reference = current ?: return
        val function = GeneratedFunction(reference, callableType, modifiers, callableAnnotations?.immutableCopy(),
            callableParameters, body, inputs.immutableCopy(), getterAnnotations?.immutableCopy(), delegate)
        val table = if (function.flags.isSetter) setters else functions
        table[function.reference] = function
        if (function.flags.isPrimary) {
            primaryConstructor = function.reference as KFunction<*>
            complete(COMPLETE_PRIMARY)
        }
        inputs.clear()
        current = null
        callableAnnotations = null
        getterAnnotations = emptyList()
        delegate = null
    }

    internal fun build(): ClassMetadata {
        finishCallable()
        finished = true
        return ClassMetadata(
            annotations = annotations?.immutableCopy(),
            superclasses = superclasses?.immutableCopy(),
            inheritedClasses = allSuperclasses?.immutableCopy(),
            supertypes = supertypes?.immutableCopy(),
            inheritedTypes = allSupertypes?.immutableCopy(),
            starProjectedType = starProjectedType,
            typeParameters = typeParameters?.immutableCopy(),
            nestedClasses = nestedClasses?.immutableCopy(),
            sealedSubclasses = sealedSubclasses?.immutableCopy(),
            companionObject = companionObject,
            primaryConstructor = primaryConstructor,
            completeness = completeness,
            annotationDefaults = annotationDefaults,
            annotationTypes = annotationTypes?.snapshot { it.snapshot() },
            // Inheritance can replace a compiled fake override. Bind only the final declaration.
            functions = functions.snapshot { function ->
                val key = function.reference
                if (key is SharedFunction) key.link(function)
                function
            },
            setters = setters.snapshot(),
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
        val index = inputs.size
        val type = requireNotNull(callableType.arguments[index].type)
        val metadata = annotations?.immutableCopy()
        val parameter = ParameterModifiers(flags)
        inputs += if (direct == null && defaults == null)
            ParameterMetadata(index, name, type, parameter, metadata, reference, modifiers.isSetter)
        else ErasedParameter(index, name, type, parameter, metadata, reference, modifiers.isSetter,
            direct?.javaObjectType, defaults?.javaObjectType)
    }

    /** A compiled fake override describes the dependency as it was at compile time. Reuse its
     * typed handle, but select the installed declaration and call body before publishing the table. */
    internal fun buildFor(
        type: KClass<*>, modifiers: ClassModifiers, lookup: (KClass<*>) -> ClassMetadata?,
    ): ClassMetadata {
        val declared = completeness.bits ushr DECLARED_SHIFT and (COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES)
        if (!modifiers.has(CLASS_LINK_MEMBERS) && declared == 0) return build()
        finishCallable()
        val slots = ArrayList<KTypeProjection>()
        for (parameter in typeParameters.orEmpty()) slots.add(KTypeProjection.invariant(Reflection.typeOf(parameter)))
        val child = type.token(slots, false)
        val linked = mutableSetOf<KCallable<*>>()
        val compiled = functions.size
        var complete = COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES
        var resolved = false
        for (edge in supertypes.orEmpty()) {
            val base = edge.classifier as? KClass<*> ?: return build()
            if (base == Any::class) continue
            if (base == type || !base.java.isAssignableFrom(type.java)) return build()
            val parent = lookup(base)
            if (skipInterface(base, modifiers, parent)) continue
            resolved = true
            complete = complete and link(parent, child, edge, linked)
        }
        // LinkedHashMap appends only signatures absent at compile time. Wait for every edge
        // before selecting an override, since an old compiled row may have disappeared.
        if (functions.size != compiled) mergeOverrides(compiled, linked)
        if (resolved && complete != 0) {
            complete(complete and declared)
            prune(complete, linked)
        }
        return build()
    }

    // A missing ancestor may gain members after a JAR replacement. Propagate the uncertainty
    // through intermediate classes. Bootstrap classes cannot be replaced this way.
    private fun skipInterface(base: KClass<*>, modifiers: ClassModifiers, parent: ClassMetadata?): Boolean {
        if (parent != null) {
            complete(parent.completeness.bits and UNINDEXED_PARENT)
            return false
        }
        if (base.java.classLoader != null) complete(UNINDEXED_PARENT)
        return base.java.isInterface && modifiers.has(CLASS_MARKER_INTERFACES)
    }

    private fun link(
        parent: ClassMetadata?, child: KType, edge: KType, linked: MutableSet<KCallable<*>>,
    ): Int {
        val arguments = parent?.typeParameters?.bind(edge.arguments) ?: return 0
        var mask = parent.completeness.bits
        for (fn in parent.functions.values) {
            if (fn.flags.isConstructor || fn.flags.isStatic || fn.visibility == KVisibility.PRIVATE) continue
            if (!inherit(parent, fn, child, arguments, linked)) mask = 0
        }
        return mask
    }

    private fun prune(complete: Int, linked: Set<KCallable<*>>) {
        val rows = functions.iterator()
        while (rows.hasNext()) {
            val (key, fn) = rows.next()
            val category = if (key is KProperty<*>) COMPLETE_PROPERTIES else COMPLETE_FUNCTIONS
            if (complete and category == 0) continue
            if (fn.flags.isDeclared || fn.flags.isConstructor || fn.flags.isStatic || key in linked) continue
            rows.remove()
            setters.remove(key)
            annotationTypes?.remove(key)
        }
    }

    private fun inherit(
        parent: ClassMetadata, source: GeneratedFunction, child: KType, arguments: Map<KTypeParameter, KTypeProjection>,
        linked: MutableSet<KCallable<*>>,
    ): Boolean {
        val ref = source.reference as? CallableReference ?: return false
        val setter = parent.setters[ref]
        val token = ref.forOwner(child.classifier as KClass<*>)
        val compiled = functions[token]
        if (compiled?.flags?.isDeclared == true || !linked.add(token) && keepFirst(compiled, source)) return true
        // A val and a var can have exactly the same getter descriptor.
        val previous = compiled?.reference
        val key = if (previous != null && (previous is KMutableProperty<*>) == (ref is KMutableProperty<*>)) previous else token
        val rebound = source.inherit(key, child, arguments) ?: return false
        functions[key] = rebound
        val writer = setter?.inherit(key, child, arguments)
        if (writer != null) setters[key] = writer else setters.remove(key)
        val markers = parent.annotationTypes?.get(ref)
        if (markers != null) {
            if (annotationTypes == null) annotationTypes = mutableMapOf()
            annotationTypes!![key] = markers.toMutableMap()
        } else annotationTypes?.remove(key)
        return true
    }

    // Full 2.4 merges modality into the first declaration. Full 2.5 selects a concrete
    // superclass method but preserves interface order for properties and interface diamonds.
    private fun keepFirst(first: GeneratedFunction?, next: GeneratedFunction): Boolean {
        if (first == null || !first.isAbstract || next.isAbstract) return true
        if (KotlinVersion.CURRENT.isAtLeast(2, 5))
            return next.reference is KProperty<*> || (next.container as KClass<*>).java.isInterface
        val bits = (first.flags.bits and FUNCTION_ABSTRACT.inv()) or (next.flags.bits and (FUNCTION_OPEN or FUNCTION_FINAL))
        functions[first.reference] = GeneratedFunction(first.reference, first.signature, FunctionModifiers(bits),
            first.metadata, first.typeParameters, first.body, first.parameters, first.getterAnnotations, first.delegate)
        return true
    }

    private fun mergeOverrides(compiled: Int, linked: Set<KCallable<*>>) {
        for (next in functions.values.drop(compiled)) {
            if (next.reference !in functions) continue
            for (fn in functions.values) {
                if (fn === next || (!fn.flags.isDeclared && fn.reference !in linked)) continue
                if (!fn.overrides(next, typeParameters.orEmpty())) continue
                val key = if (fn.flags.isDeclared || !next.narrowerThan(fn)) next.reference else fn.reference
                functions.remove(key)
                setters.remove(key)
                annotationTypes?.remove(key)
                break
            }
        }
    }

    private fun CallableReference.forOwner(type: KClass<*>): KCallable<*> = when (this) {
        is MutablePropertyReference1Impl -> InheritedVariable(type.java, this)
        is KProperty1<*, *> -> sharedProperty(type, name, signature, sharedReader(this) ?: this)
        is MutablePropertyReference2Impl -> InheritedMutableExtension(type.java, this)
        is PropertyReference2Impl -> InheritedExtension(type.java, this)
        is Function1<*, *> -> sharedFunctionReference(type, name, signature, 1)
        is Function2<*, *, *> -> sharedFunctionReference(type, name, signature, 2)
        else -> FunctionReferenceImpl((this as FunctionBase<*>).arity, type.java, name, signature, 0)
    }

    private fun GeneratedFunction.inherit(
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
            val type = if (input.index == 0) child else input.type.project(bindings) ?: return null
            val slot = input as ParameterMetadata
            val erased = if (slot.type != type) slot.erasedClass() else null
            val original = input as? ErasedParameter
            inputs.add(ErasedParameter(slot.index, slot.name, type, slot.modifiers, slot.metadata, key, flags.isSetter,
                original?.direct ?: erased, original?.defaults ?: erased))
            types.add(KTypeProjection.invariant(type))
        }
        types.add(KTypeProjection.invariant(returnType.project(bindings) ?: return null))
        val signature = (signature.classifier as KClass<*>).token(types, false)
        return GeneratedFunction(key, signature, FunctionModifiers(flags.bits and FUNCTION_DECLARED.inv()), metadata,
            method, body, inputs.immutableCopy(), getterAnnotations, delegate)
    }
}
