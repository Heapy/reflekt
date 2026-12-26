package io.heapy.reflekt.invocation

import io.heapy.reflekt.*
import kotlin.coroutines.Continuation
import kotlin.jvm.internal.CallableReference
import kotlin.reflect.*

internal class GeneratedFunction(
    val reference: KCallable<*>, val signature: KType,
    val flags: FunctionModifiers, private val metadata: List<Annotation>?,
    override val typeParameters: List<KTypeParameter>, private val invoke: (Arguments) -> Any?,
    private val inputs: List<KParameter>, val delegate: ((Arguments) -> Any?)?,
) : KFunction<Any?> {
    override val name get() = reference.name
    @OptIn(ExperimentalCompanionExtensions::class)
    override val companionExtensionClass: KClass<*>? get() = null
    override val container: KDeclarationContainer? get() = (reference as? CallableReference)?.owner
    override val parameters: List<KParameter> get() = inputs
    override val annotations get() = metadata ?: reference.annotations
    override val returnType get() = requireNotNull(signature.arguments.last().type)
    override val visibility = flags.visibility
    override val isFinal get() = flags.isFinal
    override val isOpen get() = flags.isOpen
    override val isAbstract get() = flags.isAbstract
    override val isInline get() = flags.isInline
    override val isOperator get() = flags.isOperator
    override val isInfix get() = flags.isInfix
    override val isExternal get() = flags.isExternal
    override val isSuspend = flags.isSuspend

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
