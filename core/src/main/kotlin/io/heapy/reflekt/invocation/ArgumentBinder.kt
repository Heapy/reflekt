package io.heapy.reflekt.invocation

import io.heapy.reflekt.model.PARAMETER_INLINE_DEFAULT
import java.lang.reflect.Array as JvmArray
import kotlin.coroutines.Continuation
import kotlin.reflect.KClass
import kotlin.reflect.KParameter
import kotlin.reflect.KProperty
import kotlin.reflect.KType
import kotlin.reflect.KTypeParameter
import kotlin.reflect.KTypeProjection

// Match KCallable.call directly, including the trailing continuation of a suspend call.
public typealias Arguments = Array<out Any?>

private val omittedArgument = Any()
public fun isOmitted(value: Any?): Boolean = value === omittedArgument

private fun GeneratedFunction.loadCaller(bound: BoundFunction?) {
    val reader = callerAnnotations
    // Full 2.5 discovers an unbound property directly from the JVM method.
    // A bound property still searches the descriptor for @JvmStatic.
    val descriptor = bound?.descriptorProperty == true
    if (reader != null && (descriptor || !reader.independent || reference !is KProperty<*>)) reader.read(descriptor)
    callerHeaders?.read()
    (bound ?: this).variableHeaders?.prepareCaller()
}

private fun GeneratedFunction.checkArity(args: Arguments, count: Int, bound: BoundFunction?) {
    // Full resolves the JVM caller before asking it for the expected arity.
    if (hasCallerMetadata) loadCaller(bound)
    require(args.size == count) { "$name expects $count arguments, got ${args.size}" }
}

// Full requests the Java type of an ordinary optional parameter before the
// first Map lookup. A value class, including a nullable one, skips that step.
private fun GeneratedFunction.prepareNamedCaller(): Boolean {
    if (!hasCallerMetadata) return true
    val reader = callerAnnotations
    val headers = callerHeaders
    val descriptor = variableHeaders
    if (headers == null && reader == null && descriptor == null) return false
    if (headers?.descriptorConstructor == true) {
        headers.read()
        return true
    }
    for (slot in slots) {
        if (!slot.isOptional) {
            if (slot.isVararg) descriptor?.prepareDefault(slot.index)
            continue
        }
        descriptor?.prepareDefault(slot.index)
        headers?.prepareDefault(slot.index)
        if (slot is ParameterMetadata && slot.bits and PARAMETER_INLINE_DEFAULT != 0) continue
        reader?.read()
        headers?.read()
        descriptor?.prepareCaller()
        return true
    }
    return false
}

private fun GeneratedFunction.readDefaultMethod() {
    // Selecting a default stub checks the instance method for @JvmStatic
    // after resolving the ordinary caller, even if a placeholder prepared it.
    if (metadata is DeferredAnnotations && !isConstructor && slots.firstOrNull()?.kind == KParameter.Kind.INSTANCE &&
        callerAnnotations == null)
        metadata.read()
}

// A bad unbox-impl receiver fails before JVM access, class initialization or argument conversion.
private fun GeneratedFunction.checkValueArguments(args: Arguments, bound: BoundFunction? = null) {
    if (bits and GeneratedFunction.UNBOXES_VALUES == 0) return
    for (i in 0 until (bound?.slots?.size ?: parameterCount)) {
        val value = args[i] ?: continue
        if (value === omittedArgument) continue
        val parameter = slots[bound?.physical(i) ?: i]
        if (parameter is ParameterMetadata && parameter.unboxesValue) {
            require(parameter.token.erasedClass()?.isInstance(value) == true)
        }
    }
}

// A plain call has neither a bound receiver nor an injected continuation. Keeping these
// types out of its hot path lets the JVM eliminate a caller's fresh vararg array.
internal fun GeneratedFunction.unboundArguments(args: Arguments): Arguments {
    if (isSuspend) return positional(args, null)
    checkArity(args, parameterCount, null)
    checkValueArguments(args)
    return args
}

/** Generated invokers consume the declaration's slots, including an optional trailing continuation. */
internal fun InvocationView.positional(args: Arguments, continuation: Continuation<Any?>?): Arguments {
    val target = declaration
    val bound = this as? BoundFunction
    val rawSuspend = target.isSuspend && continuation == null
    val count = (bound?.slots?.size ?: target.parameterCount) + if (rawSuspend) 1 else 0
    target.checkArity(args, count, bound)
    target.checkValueArguments(args, bound)
    if (this !== target) {
        if (bound == null) target.validateReceiver(args, defaults = false)
        checkAccess()
    }
    if (rawSuspend) {
        val completion = args.last()
        if (completion != null && completion !is Continuation<*>) {
            target.initializeOwner()
            throw IllegalArgumentException()
        }
    }
    if (bound == null && continuation == null) return args
    val values = arrayOfNulls<Any?>(target.parameterCount + if (target.isSuspend) 1 else 0)
    if (bound == null) args.copyInto(values) else bound.fill(values, args)
    if (target.isSuspend) values[target.parameterCount] = continuation ?: args.last()
    return values
}

/** The keys can be Kotlin parameters, bound parameters or Lite adapters in declaration order. */
internal fun <P> InvocationView.named(
    args: Map<out P, Any?>, keys: List<P>, continuation: Continuation<Any?>?, useOverrideDefaults: Boolean,
): Any? {
    val target = declaration
    val values = if (target.isSuspend) {
        val slots = arrayOfNulls<Any?>(target.parameterCount + 1)
        slots[target.parameterCount] = continuation
        slots
    } else arrayOfNulls(target.parameterCount)
    val defaults = bindNamed(values, args, keys, useOverrideDefaults)
    // Wide inherited defaults enter the parent invoker, which owns binding errors and target exceptions.
    return if (defaults && target.delegatesDefaults) target.body(values) else target.invoke(values, caller = null)
}

// Full compares the owning callable even for a missing key. Only the JDK immutable
// singleton with an exact published key can use identity for all the other slots.
private fun InvocationView.singleArgument(args: Map<*, *>, keys: List<*>, values: Array<Any?>): Int =
    if (fullReferences && this is GeneratedFunction && ownsNativeKeys(keys)) NativeArguments.bindSingleton(args, keys, values)
    else -1

internal object NativeArguments {
    private val singletonMapType = java.util.Collections.singletonMap(null, null).javaClass

    // Return the supplied index, including for an explicit null. No match leaves the snapshot untouched.
    @JvmStatic fun bindSingleton(args: Map<*, *>, keys: List<*>, values: Array<Any?>): Int {
        if (args.javaClass !== singletonMapType) return -1
        // SingletonMap.forEach visits its fields directly, avoiding a fresh entry set for one-shot maps.
        var index = -1
        args.forEach(java.util.function.BiConsumer { key, value ->
            for (i in keys.indices) if (keys[i] === key) {
                values[i] = value
                index = i
                break
            }
        })
        return index
    }
}

private fun <P> Map<out P, Any?>.supply(
    key: P, single: Int, values: Array<Any?>, index: Int,
): Boolean {
    if (single >= 0) return single == index
    if (key !in this) return false
    values[index] = this[key]
    return true
}

private fun <P> InvocationView.bindNamed(
    values: Array<Any?>, args: Map<out P, Any?>, keys: List<P>, useOverrideDefaults: Boolean,
): Boolean {
    val target = declaration
    val bound = this as? BoundFunction
    bound?.fill(values, positional = null)
    val callerReady = target.prepareNamedCaller()
    val single = singleArgument(args, keys, values)
    var firstDefault = target.parameterCount
    for (i in 0 until (bound?.slots?.size ?: target.parameterCount)) {
        val index = bound?.physical(i) ?: i
        if (args.supply(keys[i], single, values, index)) continue
        val parameter = target.slots[index]
        values[index] = if (parameter.isOptional && (useOverrideDefaults || !parameter.hasOverrideDefault())) {
            firstDefault = minOf(index, firstDefault)
            omittedArgument
        } else {
            require(parameter.isVararg) {
                target.callerHeaders?.describe()
                variableHeaders?.describe(target.slots)
                "Missing argument $parameter for $name"
            }
            parameter.emptyVararg()
        }
    }
    // Map lookups can revoke a grant. Check access against the completed snapshot.
    val defaults = firstDefault < target.parameterCount
    if (!callerReady) target.loadCaller(bound)
    if (defaults) target.readDefaultMethod()
    target.checkValueArguments(values)
    if (this !== target) {
        if (this !is BoundFunction) target.validateReceiver(values, defaults)
        if (target.requiresAccess(defaults)) checkAccess()
    }
    // The default stub may execute user code. Validate any following explicit arguments first.
    for (index in target.parameterCount - 1 downTo firstDefault + 1) target.validate(index, values[index], defaults = true)
    return defaults
}

// A parent invoker can only create its erased array. For an inherited vararg the caller
// sees the projected component, even when the target accepts a wider explicit array.
private fun KParameter.emptyVararg(): Any = if (this is ErasedParameter)
    JvmArray.newInstance(requireNotNull(token.erasedClass()?.componentType), 0)
else omittedArgument

/** Check logical receivers before access. Only a JVM instance needs a separate receiver type check. */
private fun GeneratedFunction.validateReceiver(args: Arguments, defaults: Boolean): Boolean {
    // The JVM static method omits its object instance. Full checks that logical slot before access.
    if (hasObjectReceiver) {
        val value = args[0]
        require(value != null && slots[0].erasedClass()?.isInstance(value) == true)
    }
    // An inner constructor's outer slot and a default stub's receiver are ordinary JVM arguments.
    if (defaults || !hasInstanceReceiver) return false
    if (args[0] == null) throw NullPointerException()
    return true
}

/** A bad argument and a target can throw the same exception. Only an owned snapshot survives the call. */
internal fun GeneratedFunction.validateArguments(args: Arguments) {
    var defaults = false
    for (i in 0 until parameterCount) {
        if (args[i] === omittedArgument && slots[i].isOptional) {
            defaults = true
            break
        }
    }
    // The JVM validates an ordinary receiver before the method-handle argument filters.
    val first = if (validateReceiver(args, defaults)) {
        validate(0, args[0], defaults)
        1
    } else 0
    for (i in parameterCount - 1 downTo first) validate(i, args[i], defaults)
}

// A nullable use or bound anywhere in the chain selects the boxed JVM slot, even for T & Any.
internal fun KType.erasedClass(): Class<*>? = erasedClass(null)

internal fun KType.erasedClass(owner: Map<KTypeParameter, KTypeProjection>?): Class<*>? {
    var current = this
    var boxed = current.isMarkedNullable
    while (true) {
        val classifier = current.classifier
        if (classifier is KClass<*>) return if (boxed) classifier.javaObjectType else classifier.javaPrimitiveType ?: classifier.java
        if (classifier !is KTypeParameter) return null
        val replacement = owner?.get(classifier)
        if (replacement != null) return replacement.type?.erasedClass()
        val bounds = classifier.upperBounds
        current = bounds.firstOrNull() ?: return null
        for (i in bounds.indices) {
            val concrete = bounds[i].classifier as? KClass<*> ?: continue
            if (!concrete.java.isInterface) {
                current = bounds[i]
                break
            }
        }
        if (current.isMarkedNullable) boxed = true
    }
}

internal fun KParameter.erasedClass(): Class<*>? = type.erasedClass()

/** Validate a later supplied slot before running an earlier default. Never retry a call. */
private fun GeneratedFunction.validate(index: Int, value: Any?, defaults: Boolean) {
    if (value === omittedArgument) return
    val parameter = slots[index]
    if (parameter is ParameterMetadata && parameter.anyErasure) return
    val original = if (parameter !is ErasedParameter) null else if (defaults) parameter.defaults else parameter.direct
    val target = original ?: parameter.erasedClass() ?: return
    try {
        when (target) {
            Boolean::class.java -> require(value is Boolean)
            Char::class.java -> require(value is Char)
            Byte::class.java -> require(value is Byte)
            Short::class.java -> shortArgument(value)
            Int::class.java -> intArgument(value)
            Long::class.java -> longArgument(value)
            Float::class.java -> floatArgument(value)
            Double::class.java -> doubleArgument(value)
            else -> require(!target.isPrimitive && (value == null || target.isInstance(value)))
        }
    } catch (bad: IllegalArgumentException) {
        initializeOwner()
        throw ConversionErrors.current.argument(bad, value, isConstructor)
    }
}

/** Whether an explicit override inherited this parameter's default from a base declaration. */
public fun KParameter.hasOverrideDefault(): Boolean = this is ParameterMetadata && overrideDefault

// JVM invocation accepts widening conversions for primitive parameters only. Use typed return values
// so the generated invoker need not box a converted argument or retry a user call after a failed cast.
public fun shortArgument(value: Any?): Short = when (value) {
    is Short -> value
    is Byte -> value.toShort()
    else -> rejectPrimitive(value)
}
public fun intArgument(value: Any?): Int = when (value) {
    is Int -> value
    is Char -> value.code
    else -> shortArgument(value).toInt()
}
public fun longArgument(value: Any?): Long = if (value is Long) value else intArgument(value).toLong()
public fun floatArgument(value: Any?): Float = if (value is Float) value else longArgument(value).toFloat()
public fun doubleArgument(value: Any?): Double = when (value) {
    is Double -> value
    is Float -> value.toDouble()
    else -> longArgument(value).toDouble()
}

// Getters change key identity while bound references omit the captured slots.
@OptIn(ExperimentalContextParameters::class)
internal fun parameterKeys(
    parameters: List<KParameter>, identity: Any?, receiverSlot: Int, captureContexts: Boolean,
): List<KParameter> = buildList {
    for (parameter in parameters) {
        if (receiverSlot >= 0 && parameter.index == receiverSlot) continue
        if (captureContexts && parameter.kind == KParameter.Kind.CONTEXT) continue
        val index = if (receiverSlot >= 0 || captureContexts) size else parameter.index
        add(ViewParameter(parameter, identity, index))
    }
}

internal fun KParameter.annotationTable(): List<Annotation>? = when (this) {
    is ViewParameter -> annotations
    is ParameterMetadata -> metadata
    else -> null
}
