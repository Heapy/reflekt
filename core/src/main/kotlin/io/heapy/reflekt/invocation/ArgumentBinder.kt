package io.heapy.reflekt.invocation

import io.heapy.reflekt.model.ErasedParameter
import io.heapy.reflekt.model.ParameterMetadata
import kotlin.coroutines.Continuation
import kotlin.reflect.KClass
import kotlin.reflect.KParameter
import kotlin.reflect.KTypeParameter
import kotlin.reflect.KVisibility

// Match KCallable.call directly, including the trailing continuation of a suspend call.
public typealias Arguments = Array<out Any?>

internal val omittedArgument = Any()
public fun isArgumentOmitted(args: Arguments, index: Int): Boolean = args[index] === omittedArgument

/** Generated invokers consume the declaration's slots, including an optional trailing continuation. */
internal fun GeneratedFunction.positional(
    args: Arguments, continuation: Continuation<Any?>?, view: InvocationView?,
): Arguments {
    val bound = view as? BoundFunction
    val rawSuspend = isSuspend && continuation == null
    val count = (bound?.parameters?.size ?: parameterCount) + if (rawSuspend) 1 else 0
    require(args.size == count) { "$name expects $count arguments, got ${args.size}" }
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
    args: Map<P, Any?>, keys: List<P>, continuation: Continuation<Any?>?, view: InvocationView?,
    useOverrideDefaults: Boolean,
): Any? {
    val values = arrayOfNulls<Any?>(parameterCount + if (isSuspend) 1 else 0)
    val defaults = bindNamed(args, keys, continuation, view, useOverrideDefaults, values)
    // Wide inherited defaults enter the parent invoker, which owns binding errors and target exceptions.
    return if (defaults && flags.delegatesDefaults) body(values) else invoke(values)
}

/** Finish all user map reads and validation before entering the target. Returns whether defaults were omitted. */
private fun <P> GeneratedFunction.bindNamed(
    args: Map<P, Any?>, keys: List<P>, continuation: Continuation<Any?>?, view: InvocationView?,
    useOverrideDefaults: Boolean, values: Array<Any?>,
): Boolean {
    val bound = view as? BoundFunction
    bound?.fill(values)
    var firstDefault = parameterCount
    for (i in 0 until (bound?.parameters?.size ?: parameterCount)) {
        val index = bound?.physical(i) ?: i
        val parameter = parameters[index]
        val key = keys[i]
        values[index] = when {
            key in args -> args[key]
            parameter.canOmit(useOverrideDefaults) -> {
                if (index < firstDefault) firstDefault = index
                omittedArgument
            }
            parameter.isVararg -> omittedArgument
            else -> throw IllegalArgumentException("Missing argument $parameter for $name")
        }
    }
    if (isSuspend) values[parameterCount] = continuation
    // A user-supplied argument map can revoke access while binding. Validate only the completed snapshot.
    val defaults = firstDefault < parameterCount
    if (view != null && bound == null) validateReceiver(values, defaults)
    // A protected JVM constructor has a public mask stub. Explicit calls still use the protected entry.
    if (view != null && !(defaults && flags.isConstructor && visibility == KVisibility.PROTECTED)) view.checkAccess()
    if (firstDefault + 1 < parameterCount) validateAfterDefault(values, firstDefault + 1)
    return defaults
}

// The default stub may execute user code. Validate any following explicit arguments first.
private fun GeneratedFunction.validateAfterDefault(values: Arguments, start: Int) {
    for (index in start until parameterCount) {
        val value = values[index]
        if (value !== omittedArgument) parameters[index].validate(value, defaults = true)
    }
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
    if (!flags.isConstructor && !defaults && receiver.kind == KParameter.Kind.INSTANCE) throw NullPointerException()
}

/** A bad argument and a target can throw the same exception. Check slots only on this cold path. */
internal fun GeneratedFunction.validateArguments(args: Arguments) {
    val defaults = parameters.indices.any { args[it] === omittedArgument && parameters[it].isOptional }
    validateReceiver(args, defaults)
    for (i in parameters.indices) if (args[i] !== omittedArgument) parameters[i].validate(args[i], defaults)
}

internal fun KParameter.erasedClass(): KClass<*>? {
    var classifier = type.classifier
    while (classifier is KTypeParameter) {
        val bounds = classifier.upperBounds
        val concrete = bounds.firstOrNull { (it.classifier as? KClass<*>)?.java?.isInterface == false }
        classifier = (concrete ?: bounds.firstOrNull())?.classifier
    }
    return classifier as? KClass<*>
}

/** Validate a later supplied slot before running an earlier default. Never retry a call. */
private fun KParameter.validate(value: Any?, defaults: Boolean) {
    if (this is ParameterMetadata && anyErasure) return
    if (this is ErasedParameter) {
        val slot = if (defaults) this.defaults else direct
        if (slot != null) {
            require(value == null || slot.isInstance(value))
            return
        }
    }
    val target = erasedClass() ?: return
    if (value == null) {
        if (!type.isMarkedNullable && target.javaPrimitiveType != null) throw IllegalArgumentException()
        return
    }
    if (target.isInstance(value)) return
    if (type.isMarkedNullable) throw IllegalArgumentException()
    when (target) {
        Short::class -> shortArgument(value)
        Int::class -> intArgument(value)
        Long::class -> longArgument(value)
        Float::class -> floatArgument(value)
        Double::class -> doubleArgument(value)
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
