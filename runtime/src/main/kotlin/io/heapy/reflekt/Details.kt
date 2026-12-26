package io.heapy.reflekt

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.Reflection
import kotlin.reflect.*
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlin.reflect.full.callSuspend
import kotlin.reflect.full.callSuspendBy

/** Populated once, on first reflective use of a class. Discovery needs only the smaller type index. */
class Details internal constructor() {
    internal val values = mutableMapOf<String, Any?>()
    internal val publicLists = ConcurrentHashMap<String, List<KCallable<*>>>(2)
    internal val functions = mutableMapOf<KCallable<*>, GeneratedFunction>()
    internal val setters = mutableMapOf<KCallable<*>, GeneratedFunction>()
    internal val byName by lazy {
        if ("completeFunctions" !in values || "completeProperties" !in values) emptyMap()
        else uniqueNames(functions.values, { it.name }) { fn ->
            if ("constructor" in fn.flags) null else expose(fn.reference).takeUnless(::hasAccessGrant)
        }
    }

    internal var singleConstructor: KFunction<*>? = null
        private set

    fun put(name: String, value: Any?) {
        values[name] = value
        if (name == "completeConstructors") {
            val only = functions.values.singleOrNull { "constructor" in it.flags }
            if (only?.visibility == KVisibility.PUBLIC) singleConstructor = only.reference as KFunction<*>
        }
    }

    private val typeParameters = mutableListOf<KTypeParameter>()

    private val methodParameters = mutableListOf<KTypeParameter>()

    fun declare(owner: Any, name: String, variance: String) {
        val parameter = Reflection.typeParameter(owner, name, KVariance.valueOf(variance), false)
        if (owner is KClass<*>) {
            typeParameters += parameter
            values["typeParameters"] = typeParameters
        } else methodParameters += parameter
    }

    private fun typeParameter(index: Int) = if (index < typeParameters.size) typeParameters[index]
        else methodParameters[index - typeParameters.size]

    fun bounds(index: Int, vararg bounds: KType) {
        Reflection.setUpperBounds(typeParameter(index), *bounds)
    }

    fun parameterType(index: Int, nullable: Boolean): KType {
        val parameter = typeParameter(index)
        return if (nullable) Reflection.nullableTypeOf(parameter) else Reflection.typeOf(parameter)
    }

    fun classType(type: KClass<*>, nullable: Boolean, vararg args: KTypeProjection) =
        if (nullable) Reflection.nullableTypeOf(type.java, *args) else Reflection.typeOf(type.java, *args)

    fun projection(variance: String, type: KType?) =
        if (type == null) KTypeProjection.STAR else KTypeProjection(KVariance.valueOf(variance), type)

    fun add(
        reference: KCallable<*>, signature: KType, flags: String, annotations: List<Annotation>?,
        invoke: (Arguments) -> Any?,
    ) {
        val function = GeneratedFunction(reference, signature, flags.split(' ').toSet(), annotations, methodParameters.toList(), invoke)
        methodParameters.clear()
        (if ("setter" in function.flags) setters else functions)[reference] = function
        if ("primary" in function.flags) values["primaryConstructor"] = reference
        last = function
    }

    @Suppress("UNCHECKED_CAST")
    fun addSuspend(
        reference: KCallable<*>, signature: KType, flags: String, annotations: List<Annotation>?,
        invoke: suspend (Arguments) -> Any?,
    ) {
        add(reference, signature, "$flags suspend", annotations) { args ->
            invoke.startCoroutineUninterceptedOrReturn(args, args.last() as Continuation<Any?>)
        }
    }

    fun addAnyMethod(name: String, signature: KType, flags: String) = inherited(name, signature, flags)

    fun delegate(read: (Arguments) -> Any?) { last.delegate = read }

    private lateinit var last: GeneratedFunction

    fun parameter(name: String?, kind: String, optional: Boolean, vararg: Boolean, annotations: List<Annotation>?) {
        last.parameter(name, KParameter.Kind.valueOf(kind), optional, vararg, annotations)
    }
}

// Match KCallable.call directly, including the trailing continuation of a suspend call.
internal typealias Arguments = Array<out Any?>

private object Missing
fun isArgumentOmitted(args: Arguments, index: Int) = args[index] === Missing

private class Parameter(
    override val index: Int, override val name: String?, override val type: KType,
    override val kind: KParameter.Kind, override val isOptional: Boolean, override val isVararg: Boolean,
    private val metadata: List<Annotation>?, private val reference: KCallable<*>,
) : KParameter {
    override val annotations get() = metadata ?: reference.parameters[index].annotations
    override fun toString() = name ?: kind.name
}

internal class GeneratedFunction(
    val reference: KCallable<*>, val signature: KType,
    val flags: Set<String>, private val metadata: List<Annotation>?,
    override val typeParameters: List<KTypeParameter>, private val invoke: (Arguments) -> Any?,
) : KFunction<Any?> {
    var delegate: ((Arguments) -> Any?)? = null
    private val inputs = mutableListOf<KParameter>()
    fun parameter(name: String?, kind: KParameter.Kind, optional: Boolean, vararg: Boolean, annotations: List<Annotation>?) {
        val index = inputs.size
        inputs += Parameter(index, name, requireNotNull(signature.arguments[index].type), kind, optional, vararg, annotations, reference)
    }

    override val name get() = reference.name
    @OptIn(ExperimentalCompanionExtensions::class)
    override val companionExtensionClass: KClass<*>? get() = null
    override val container: KDeclarationContainer? get() = (reference as? CallableReference)?.owner
    override val parameters: List<KParameter> get() = inputs
    override val annotations get() = metadata ?: reference.annotations
    override val returnType get() = requireNotNull(signature.arguments.last().type)
    override val visibility = KVisibility.entries.first { it.name in flags }
    override val isFinal get() = "FINAL" in flags
    override val isOpen get() = "OPEN" in flags
    override val isAbstract get() = "ABSTRACT" in flags
    override val isInline get() = "inline" in flags
    override val isOperator get() = "operator" in flags
    override val isInfix get() = "infix" in flags
    override val isExternal get() = "external" in flags
    override val isSuspend = "suspend" in flags

    override fun call(vararg args: Any?): Any? {
        val count = inputs.size + if (isSuspend) 1 else 0
        require(args.size == count) { "$name expects $count arguments, got ${args.size}" }
        return invoke(args)
    }

    override fun callBy(args: Map<KParameter, Any?>): Any? = dispatch(args, null)

    fun dispatch(args: Map<KParameter, Any?>, continuation: Continuation<Any?>?) =
        dispatchBy(args, inputs, continuation)

    // Both Kotlin and Lite supply keys in declaration order. Read the caller's map in place.
    fun <P> dispatchBy(args: Map<P, Any?>, keys: List<P>, continuation: Continuation<Any?>?): Any? {
        val values = arrayOfNulls<Any?>(inputs.size + if (isSuspend) 1 else 0)
        for (index in inputs.indices) {
            val parameter = inputs[index]
            val key = keys[index]
            values[index] = when {
                key in args -> args[key]
                parameter.isOptional || parameter.isVararg -> Missing
                else -> throw IllegalArgumentException("Missing argument $parameter for $name")
            }
        }
        if (isSuspend) values[inputs.size] = requireNotNull(continuation) { "Use callSuspendBy for $name" }
        return invoke(values)
    }
}

private data class BoundParameter(val original: KParameter) : KParameter by original {
    override val index get() = original.index - 1
}

private class BoundFunction(
    private val function: GeneratedFunction, private val receiver: Any?,
) : KFunction<Any?> by function {
    override val parameters = function.parameters.drop(1).map(::BoundParameter)

    override fun call(vararg args: Any?) = function.call(receiver, *args)

    override fun callBy(args: Map<KParameter, Any?>) = dispatch(args, null)

    fun dispatch(args: Map<KParameter, Any?>, continuation: Continuation<Any?>?) = function.dispatch(buildMap {
        put(function.parameters.first(), receiver)
        for (parameter in parameters) if (parameter in args) put(parameter.original, args[parameter])
    }, continuation)
}

// A hot call can reuse the catalog's own unbound reference without constructing its owner again.
// Collisions only evict a hint. Never retain caller-owned references, receivers or access grants.
private val recentFunctions = AtomicReferenceArray<GeneratedFunction>(256)

private fun KCallable<*>.lookup(setter: Boolean = false): KFunction<Any?>? {
    val ref = this as? CallableReference ?: return checkedAccessor(this, setter)
    val unbound = ref.boundReceiver === CallableReference.NO_RECEIVER
    val slot = if (unbound && !setter) System.identityHashCode(this) and (recentFunctions.length() - 1) else -1
    if (slot >= 0) {
        val cached = recentFunctions[slot]
        if (cached?.reference === this) return cached
    }
    val owner = ref.owner
    val details = if (owner is KClass<*>) {
        val entry = lookup.entry(owner) ?: return null
        if (ref.name == "<init>") entry.constructorDetails else entry.details
    } else catalog.topLevel[owner]?.get(ref.signature)?.value
    if (details == null) return null
    val functions = if (setter) details.setters else details.functions
    if (unbound) {
        val result = functions[this] ?: return null
        if (slot >= 0 && result.reference === this) recentFunctions.lazySet(slot, result)
        return result
    }
    val function = functions.entries.firstOrNull { (key, _) ->
        key is CallableReference && key.signature == ref.signature
    }?.value ?: return null
    return BoundFunction(function, ref.boundReceiver)
}

@Suppress("UNCHECKED_CAST")
fun <T> indexedFunction(reference: KFunction<T>): KFunction<T> =
    reference.lookup() as? KFunction<T> ?: reference

@Suppress("UNCHECKED_CAST")
fun <T> indexedCallable(reference: KCallable<T>): KCallable<T> =
    reference.lookup() as? KCallable<T> ?: reference

@Suppress("UNCHECKED_CAST")
fun <V> indexedGetter0(property: KProperty0<V>): KProperty0.Getter<V> {
    val function = property.lookup() as? KFunction<V> ?: return property.getter
    return object : KProperty0.Getter<V>, KFunction<V> by function {
        override val property get() = property
        override val name get() = "<get-${property.name}>"
        override fun invoke() = property.get()
    }
}

@Suppress("UNCHECKED_CAST")
fun <T, V> indexedGetter1(property: KProperty1<T, V>): KProperty1.Getter<T, V> {
    val function = property.lookup() as? KFunction<V> ?: return property.getter
    return object : KProperty1.Getter<T, V>, KFunction<V> by function {
        override val property get() = property
        override val name get() = "<get-${property.name}>"
        override fun invoke(receiver: T) = property.get(receiver)
    }
}

@Suppress("UNCHECKED_CAST")
fun <T, E, V> indexedGetter2(property: KProperty2<T, E, V>): KProperty2.Getter<T, E, V> {
    val function = property.lookup() as? KFunction<V> ?: return property.getter
    return object : KProperty2.Getter<T, E, V>, KFunction<V> by function {
        override val property get() = property
        override val name get() = "<get-${property.name}>"
        override fun invoke(receiver: T, extension: E) = property.get(receiver, extension)
    }
}

fun indexedIsLateinit(property: KProperty<*>) =
    (property.lookup() as? GeneratedFunction)?.let { "lateinit" in it.flags } ?: property.isLateinit

fun indexedIsConst(property: KProperty<*>) =
    (property.lookup() as? GeneratedFunction)?.let { "const" in it.flags } ?: property.isConst

@Suppress("UNCHECKED_CAST")
fun <V> indexedSetter0(property: KMutableProperty0<V>): KMutableProperty0.Setter<V> {
    val function = property.lookup(setter = true) as? KFunction<Unit> ?: return property.setter
    return object : KMutableProperty0.Setter<V>, KFunction<Unit> by function {
        override val property get() = property
        override val name get() = "<set-${property.name}>"
        override fun invoke(value: V) = property.set(value)
    }
}

@Suppress("UNCHECKED_CAST")
fun <T, V> indexedSetter1(property: KMutableProperty1<T, V>): KMutableProperty1.Setter<T, V> {
    val function = property.lookup(setter = true) as? KFunction<Unit> ?: return property.setter
    return object : KMutableProperty1.Setter<T, V>, KFunction<Unit> by function {
        override val property get() = property
        override val name get() = "<set-${property.name}>"
        override fun invoke(receiver: T, value: V) = property.set(receiver, value)
    }
}

@Suppress("UNCHECKED_CAST")
fun <T, E, V> indexedSetter2(property: KMutableProperty2<T, E, V>): KMutableProperty2.Setter<T, E, V> {
    val function = property.lookup(setter = true) as? KFunction<Unit> ?: return property.setter
    return object : KMutableProperty2.Setter<T, E, V>, KFunction<Unit> by function {
        override val property get() = property
        override val name get() = "<set-${property.name}>"
        override fun invoke(receiver: T, extension: E, value: V) = property.set(receiver, extension, value)
    }
}

fun indexedInstanceParameter(reference: KCallable<*>) =
    indexedCallable(reference).parameters.singleOrNull { it.kind == KParameter.Kind.INSTANCE }

fun indexedExtensionReceiverParameter(reference: KCallable<*>) =
    indexedCallable(reference).parameters.singleOrNull { it.kind == KParameter.Kind.EXTENSION_RECEIVER }

fun indexedValueParameters(reference: KCallable<*>) =
    indexedCallable(reference).parameters.filter { it.kind == KParameter.Kind.VALUE }

fun indexedFindParameterByName(reference: KCallable<*>, name: String) =
    indexedCallable(reference).parameters.singleOrNull { it.name == name }

private fun KFunction<*>.provided(args: Arguments) = buildMap {
    parameters.forEachIndexed { index, parameter ->
        if (!isArgumentOmitted(args, index)) put(parameter, args[index])
    }
}

/** Inherited defaults belong to the declaration that introduced them. Dispatch on the original instance. */
fun callInherited(reference: KFunction<*>, args: Arguments): Any? =
    indexedFunction(reference).run { callBy(provided(args)) }

suspend fun callInheritedSuspend(reference: KFunction<*>, args: Arguments): Any? =
    indexedCallSuspendBy(reference, indexedFunction(reference).provided(args))

@Suppress("UNCHECKED_CAST")
suspend fun <R> indexedCallSuspend(reference: KCallable<R>, vararg args: Any?): R {
    val function = checkedInvocation(reference) ?: reference.lookup() ?: return reference.callSuspend(*args)
    if (!function.isSuspend) return function.call(*args) as R
    return suspendCoroutineUninterceptedOrReturn<Any?> { continuation ->
        function.call(*args, continuation)
    } as R
}

@Suppress("UNCHECKED_CAST")
suspend fun <R> indexedCallSuspendBy(reference: KCallable<R>, args: Map<KParameter, Any?>): R {
    val function = checkedInvocation(reference) ?: reference.lookup() ?: return reference.callSuspendBy(args)
    if (!function.isSuspend) return function.callBy(args) as R
    return suspendCoroutineUninterceptedOrReturn<Any?> { continuation ->
        when (function) {
            is GeneratedFunction -> function.dispatch(args, continuation)
            is BoundFunction -> function.dispatch(args, continuation)
            else -> error("Expected an indexed function")
        }
    } as R
}
