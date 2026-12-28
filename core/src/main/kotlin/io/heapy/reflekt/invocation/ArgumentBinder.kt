package io.heapy.reflekt.invocation

import io.heapy.reflekt.model.ErasedParameter
import io.heapy.reflekt.model.ParameterMetadata
import kotlin.coroutines.Continuation
import kotlin.reflect.KClass
import kotlin.reflect.KParameter
import kotlin.reflect.KTypeParameter

// Match KCallable.call directly, including the trailing continuation of a suspend call.
public typealias Arguments = Array<out Any?>

internal val omittedArgument = Any()
public fun isOmitted(value: Any?): Boolean = value === omittedArgument

private fun GeneratedFunction.checkArity(args: Arguments, count: Int) {
    require(args.size == count) { "$name expects $count arguments, got ${args.size}" }
}

// A plain call has neither a bound receiver nor an injected continuation. Keeping these
// types out of its hot path lets the JVM eliminate a caller's fresh vararg array.
internal fun GeneratedFunction.unboundArguments(args: Arguments): Arguments {
    if (isSuspend) return positional(args, null, null)
    checkArity(args, parameterCount)
    return args
}

/** Generated invokers consume the declaration's slots, including an optional trailing continuation. */
internal fun GeneratedFunction.positional(
    args: Arguments, continuation: Continuation<Any?>?, view: InvocationView?,
): Arguments {
    val bound = view as? BoundFunction
    val rawSuspend = isSuspend && continuation == null
    val count = (bound?.parameters?.size ?: parameterCount) + if (rawSuspend) 1 else 0
    checkArity(args, count)
    if (view != null && bound == null) validateReceiver(args, defaults = false)
    view?.checkAccess()
    if (rawSuspend) {
        val completion = args.last()
        require(completion == null || completion is Continuation<*>)
    }
    if (bound == null && continuation == null) return args
    val values = arrayOfNulls<Any?>(parameterCount + if (isSuspend) 1 else 0)
    if (bound == null) args.copyInto(values) else bound.fill(values, args)
    if (isSuspend) values[parameterCount] = continuation ?: args.last()
    return values
}

/** The keys can be Kotlin parameters, bound parameters or Lite adapters in declaration order. */
internal fun <P> GeneratedFunction.named(
    args: Map<out P, Any?>, keys: List<P>, continuation: Continuation<Any?>?, view: InvocationView?,
    useOverrideDefaults: Boolean,
): Any? {
    val values = arrayOfNulls<Any?>(parameterCount + if (isSuspend) 1 else 0)
    val defaults = bindNamed(args, keys, continuation, view, useOverrideDefaults, values)
    // Wide inherited defaults enter the parent invoker, which owns binding errors and target exceptions.
    return if (defaults && delegatesDefaults) body(values) else invoke(values, caller = null)
}

/** Finish all user map reads and validation before entering the target. Returns whether defaults were omitted. */
private fun <P> GeneratedFunction.bindNamed(
    args: Map<out P, Any?>, keys: List<P>, continuation: Continuation<Any?>?, view: InvocationView?,
    useOverrideDefaults: Boolean, values: Array<Any?>,
): Boolean {
    val bound = view as? BoundFunction
    bound?.fill(values)
    var firstDefault = parameterCount
    for (i in 0 until (bound?.parameters?.size ?: parameterCount)) {
        val index = bound?.physical(i) ?: i
        val key = keys[i]
        if (key in args) {
            values[index] = args[key]
            continue
        }
        val parameter = parameters[index]
        if (parameter.canOmit(useOverrideDefaults)) {
            if (index < firstDefault) firstDefault = index
        } else {
            require(parameter.isVararg) { "Missing argument $parameter for $name" }
        }
        values[index] = omittedArgument
    }
    if (isSuspend) values[parameterCount] = continuation
    // A user-supplied argument map can revoke access while binding. Validate only the completed snapshot.
    val defaults = firstDefault < parameterCount
    if (view != null && bound == null) validateReceiver(values, defaults)
    if (view != null && requiresAccess(defaults)) view.checkAccess()
    // The default stub may execute user code. Validate any following explicit arguments first.
    for (index in firstDefault + 1 until parameterCount) {
        val value = values[index]
        if (value !== omittedArgument) parameters[index].validate(value, defaults = true)
    }
    return defaults
}

// Only inspect the override policy on omission. Probing the map ahead of time can run user code twice.
private fun KParameter.canOmit(useOverrideDefaults: Boolean) =
    isOptional && (useOverrideDefaults || !hasOverrideDefault())

private fun GeneratedFunction.validateReceiver(args: Arguments, defaults: Boolean) {
    val receiver = parameters.firstOrNull() ?: return
    val value = args.firstOrNull()
    // The JVM static method omits its object instance. Full checks that logical slot before access.
    if (receiver is ParameterMetadata && receiver.objectReceiver) {
        require(value != null && receiver.erasedClass()?.isInstance(value) == true)
    }
    if (value != null) return
    // An inner constructor's outer slot and a default stub's receiver are ordinary JVM arguments.
    if (!isConstructor && !defaults && receiver.kind == KParameter.Kind.INSTANCE) throw NullPointerException()
}

/** A bad argument and a target can throw the same exception. Only an owned snapshot survives the call. */
internal fun GeneratedFunction.validateArguments(args: Arguments) {
    var defaults = false
    for (i in 0 until parameterCount) {
        if (args[i] === omittedArgument && parameters[i].isOptional) {
            defaults = true
            break
        }
    }
    validateReceiver(args, defaults)
    for (i in parameters.indices) if (args[i] !== omittedArgument) parameters[i].validate(args[i], defaults)
}

// A nullable use or bound anywhere in the chain selects the boxed JVM slot, even for T & Any.
internal fun KParameter.erasedClass(): Class<*>? {
    var current = type
    var boxed = current.isMarkedNullable
    while (true) {
        val classifier = current.classifier
        if (classifier is KClass<*>) return if (boxed) classifier.javaObjectType else classifier.javaPrimitiveType ?: classifier.java
        if (classifier !is KTypeParameter) return null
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

/** Validate a later supplied slot before running an earlier default. Never retry a call. */
private fun KParameter.validate(value: Any?, defaults: Boolean) {
    if (this is ParameterMetadata && anyErasure) return
    val original = if (this !is ErasedParameter) null else if (defaults) this.defaults else direct
    val target = original ?: erasedClass() ?: return
    if (!target.isPrimitive) {
        require(value == null || target.isInstance(value))
        return
    }
    when (target) {
        Boolean::class.java -> require(value is Boolean)
        Char::class.java -> require(value is Char)
        Byte::class.java -> require(value is Byte)
        Short::class.java -> shortArgument(value)
        Int::class.java -> intArgument(value)
        Long::class.java -> longArgument(value)
        Float::class.java -> floatArgument(value)
        Double::class.java -> doubleArgument(value)
        else -> throw IllegalArgumentException()
    }
}

/** Whether an explicit override inherited this parameter's default from a base declaration. */
public fun KParameter.hasOverrideDefault(): Boolean = this is ParameterMetadata && overrideDefault

// JVM invocation accepts widening conversions for primitive parameters only. Use typed return values
// so the generated invoker need not box a converted argument or retry a user call after a failed cast.
public fun shortArgument(value: Any?): Short = when (value) {
    is Short -> value
    is Byte -> value.toShort()
    else -> throw IllegalArgumentException()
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
