package io.heapy.reflekt.invocation

import io.heapy.reflekt.*
import io.heapy.reflekt.metadata.ErasedParameter
import io.heapy.reflekt.metadata.ParameterMetadata
import kotlin.coroutines.Continuation
import kotlin.jvm.internal.CallableReference.NO_RECEIVER
import kotlin.reflect.KClass
import kotlin.reflect.KParameter
import kotlin.reflect.KTypeParameter

/** Whether an explicit override inherited this parameter's default from a base declaration. */
public fun KParameter.hasOverrideDefault(): Boolean = this is ParameterMetadata && overrideDefault

/** Generated invokers consume the declaration's slots, including an optional trailing continuation. */
internal fun GeneratedFunction.positional(
    args: Arguments, receiver: Any?, continuation: Continuation<Any?>?,
): Arguments {
    val offset = if (receiver === NO_RECEIVER) 0 else 1
    val hasContinuation = isSuspend && continuation != null
    val count = parameters.size - offset + if (isSuspend && !hasContinuation) 1 else 0
    require(args.size == count) { "$name expects $count arguments, got ${args.size}" }
    if (isSuspend && !hasContinuation) {
        val completion = args.last()
        require(completion == null || completion is Continuation<*>)
    }
    if (offset == 0 && !hasContinuation) return args
    val values = arrayOfNulls<Any?>(parameters.size + if (isSuspend) 1 else 0)
    if (offset != 0) values[0] = receiver
    args.copyInto(values, offset)
    if (hasContinuation) values[parameters.size] = continuation
    return values
}

/** The keys can be Kotlin parameters, bound parameters or Lite adapters in declaration order. */
internal fun <P> GeneratedFunction.named(
    args: Map<P, Any?>, keys: List<P>, receiver: Any?, continuation: Continuation<Any?>?,
): Any? {
    val offset = if (receiver === NO_RECEIVER) 0 else 1
    val values = arrayOfNulls<Any?>(parameters.size + if (isSuspend) 1 else 0)
    if (offset != 0) values[0] = receiver
    var omitted = false
    for (index in offset until parameters.size) {
        val parameter = parameters[index]
        val key = keys[index - offset]
        values[index] = when {
            key in args -> {
                val value = args[key]
                if (omitted) parameter.validate(value, defaults = true)
                value
            }
            parameter.isOptional -> {
                omitted = true
                omittedArgument
            }
            parameter.isVararg -> omittedArgument
            else -> throw IllegalArgumentException("Missing argument $parameter for $name")
        }
    }
    if (isSuspend) values[parameters.size] = continuation
    // Wide inherited defaults enter the parent invoker, which owns binding errors and target exceptions.
    return if (omitted && flags.delegatesDefaults) body(values) else invoke(values)
}

/** A bad argument and a target can throw the same exception. Check slots only on this cold path. */
internal fun GeneratedFunction.failure(args: Arguments, failure: Throwable): Throwable {
    if (failure is ClassCastException || failure is NullPointerException || failure is IllegalArgumentException) {
        val defaults = parameters.indices.any { args[it] === omittedArgument && parameters[it].isOptional }
        if (args.firstOrNull() == null) {
            val receiver = parameters.firstOrNull()
            if (receiver is ParameterMetadata && receiver.objectReceiver) throw IllegalArgumentException()
            // An inner constructor's outer slot and a default stub's receiver are ordinary JVM arguments.
            if (!flags.isConstructor && !defaults && receiver?.kind == KParameter.Kind.INSTANCE) throw NullPointerException()
        }
        for (i in parameters.indices) if (args[i] !== omittedArgument) parameters[i].validate(args[i], defaults)
    }
    return invocationFailure(failure)
}

private fun KParameter.erasedClass(): KClass<*>? {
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
