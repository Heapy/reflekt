package io.heapy.reflekt.metadata

import io.heapy.reflekt.model.*
import io.heapy.reflekt.invocation.invokeAny
import io.heapy.reflekt.invocation.sharedBody
import io.heapy.reflekt.invocation.sharedFunction
import io.heapy.reflekt.invocation.Arguments
import io.heapy.reflekt.invocation.GeneratedFunction
import kotlin.jvm.internal.Reflection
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
    internal var annotationTypes: MutableMap<KCallable<*>, MutableMap<KClass<out Annotation>, List<String>>>? = null
        private set
    internal val functions = mutableMapOf<KCallable<*>, GeneratedFunction>()
    internal val setters = mutableMapOf<KCallable<*>, GeneratedFunction>()
    internal var annotationDefaults: ((String) -> Any)? = null
        private set
    internal var annotations: List<Annotation>? = null
        private set
    internal var superclasses: List<KClass<*>>? = null
        private set
    internal var allSuperclasses: List<KClass<*>>? = null
        private set
    internal var supertypes: List<KType>? = null
        private set
    internal var allSupertypes: List<KType>? = null
        private set
    internal var starProjectedType: KType? = null
        private set
    internal var typeParameters: List<KTypeParameter>? = null
        private set
    internal var nestedClasses: List<KClass<*>>? = null
        private set
    internal var sealedSubclasses: List<KClass<*>>? = null
        private set
    internal var companionObject: KClass<*>? = null
        private set
    internal var primaryConstructor: KFunction<*>? = null
        private set
    internal var completeness = Completeness()
        private set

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

    public fun annotationDefaults(read: (String) -> Any) { annotationDefaults = read }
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

    public fun parameterType(index: Int, nullable: Boolean): KType {
        val parameter = typeParameter(index)
        return if (nullable) Reflection.nullableTypeOf(parameter) else Reflection.typeOf(parameter)
    }

    public fun classType(type: KClass<*>, nullable: Boolean, vararg args: KTypeProjection): KType =
        if (nullable) Reflection.nullableTypeOf(type.java, *args) else Reflection.typeOf(type.java, *args)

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
        return ClassMetadata(this)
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

    /** Reuse the typed call body when there is no argument synthesis to perform. */
    public fun addShared(
        reference: KCallable<*>, flags: Int, result: KType, first: KType?, second: KType?,
    ): Unit = addPlain(reference, flags, result, first, second, reference.sharedBody())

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
                val fn = sharedFunction(owner, name, "equals(Ljava/lang/Object;)Z") { value: Any?, other: Any? ->
                    invokeAny(value) { it.equals(other) }
                }
                add(fn, signature, flags, emptyList()) { it[0]!!.equals(it[1]) }
            }
            "hashCode" -> {
                val fn = sharedFunction(owner, name, "hashCode()I") { value: Any? -> invokeAny(value) { it.hashCode() } }
                add(fn, signature, flags, emptyList()) { it[0]!!.hashCode() }
            }
            "toString" -> {
                val fn = sharedFunction(owner, name, "toString()Ljava/lang/String;") { value: Any? ->
                    invokeAny(value) { it.toString() }
                }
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
        else ErasedParameter(index, name, type, parameter, metadata, reference, modifiers.isSetter, direct, defaults)
    }
}
