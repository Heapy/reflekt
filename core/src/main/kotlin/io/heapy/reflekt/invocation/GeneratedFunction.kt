package io.heapy.reflekt.invocation

import io.heapy.reflekt.model.FunctionModifiers
import io.heapy.reflekt.model.fullReferences
import kotlin.coroutines.Continuation
import kotlin.jvm.internal.CallableReference
import kotlin.reflect.*

internal class GeneratedFunction(
    @JvmField val reference: KCallable<*>, @JvmField val signature: KType,
    @get:JvmName("getModifierBits") val flags: FunctionModifiers, @JvmField val metadata: List<Annotation>?,
    override val typeParameters: List<KTypeParameter>, @JvmField internal val body: (Arguments) -> Any?,
    private val inputs: List<KParameter>, @JvmField val getterAnnotations: List<Annotation>?, @JvmField val delegate: ((Arguments) -> Any?)?,
) : IndexedInvoker {
    override val name get() = reference.name
    @OptIn(ExperimentalCompanionExtensions::class)
    override val companionExtensionClass: KClass<*>? get() = null
    override val container: KDeclarationContainer? get() = (reference as? CallableReference)?.owner
    override val parameters: List<KParameter> get() = inputs
    // The builder has frozen the declaration's slots. Bound views expose their own parameter list.
    @JvmField val parameterCount = inputs.size
    override val annotations get() = metadata ?:
        if (flags.isSetter) (reference as KMutableProperty<*>).setter.annotations else reference.annotations
    override val returnType: KType get() {
        val token = requireNotNull(signature.arguments.last().type)
        return if (flags.hasMarkedReturn && fullReferences) reference.returnType else token
    }
    override val visibility get() = flags.visibility
    val isConst get() = flags.isConst
    val isLateinit get() = flags.isLateinit
    override val isFinal get() = flags.isFinal
    override val isOpen get() = flags.isOpen
    override val isAbstract get() = flags.isAbstract
    override val isInline get() = flags.isInline
    override val isOperator get() = flags.isOperator
    override val isInfix get() = flags.isInfix
    override val isExternal get() = flags.isExternal
    override val isSuspend = flags.isSuspend

    internal fun invoke(args: Arguments, caller: Arguments?): Any? {
        if (flags.checkedBody) return body(args)
        // Java callers can alias their vararg array from inside a throwing target.
        // Keep short calls in locals. Only longer borrowed arrays need eager validation.
        val checkBefore = args.size > 3 && args === caller
        if (checkBefore) validateArguments(args)
        val first = args.getOrNull(0)
        val second = args.getOrNull(1)
        val third = args.getOrNull(2)
        return try {
            body(args)
        } catch (cause: Throwable) {
            throw failure(cause, checkBefore, if (args === caller) null else args, first, second, third)
        }
    }

    internal fun failure(
        cause: Throwable, checked: Boolean, owned: Arguments?, first: Any?, second: Any?, third: Any?,
    ): Throwable {
        if (!checked && (cause is ClassCastException || cause is NullPointerException || cause is IllegalArgumentException)) {
            validateArguments(owned ?: arrayOf(first, second, third))
        }
        return invocationFailure(cause, if (flags.isConstructor) container as? KClass<*> else null)
    }

    override fun dispatch(args: Arguments, continuation: Continuation<Any?>?): Any? =
        invoke(positional(args, continuation, null), args)

    override fun <P> dispatchBy(
        args: Map<P, Any?>, keys: List<P>, continuation: Continuation<Any?>?, useOverrideDefaults: Boolean,
    ): Any? =
        named(args, keys, continuation, null, useOverrideDefaults)

    override fun call(vararg args: Any?): Any? = dispatch(args, null)
    override fun callBy(args: Map<KParameter, Any?>): Any? = dispatchBy(args, parameters, null, useOverrideDefaults = true)
}
