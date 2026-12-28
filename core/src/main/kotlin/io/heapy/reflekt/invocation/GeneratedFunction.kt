package io.heapy.reflekt.invocation

import io.heapy.reflekt.model.FunctionModifiers
import kotlin.coroutines.Continuation
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.ClassBasedDeclarationContainer
import kotlin.reflect.*

internal class GeneratedFunction(
    @JvmField val reference: KCallable<*>, @JvmField val signature: KType,
    bits: Int, @JvmField val metadata: List<Annotation>?,
    override val typeParameters: List<KTypeParameter>, @JvmField internal val body: (Arguments) -> Any?,
    override val parameters: List<KParameter>, @JvmField val getterAnnotations: List<Annotation>?, @JvmField val delegate: ((Arguments) -> Any?)?,
) : FunctionModifiers(bits), IndexedInvoker {
    override val name get() = reference.name
    @OptIn(ExperimentalCompanionExtensions::class)
    override val companionExtensionClass: KClass<*>? get() = null
    override val container: KDeclarationContainer? get() = (reference as? CallableReference)?.owner
    // The builder has frozen the declaration's slots. Bound views expose their own parameter list.
    @JvmField val parameterCount = parameters.size
    override val annotations get() = metadata ?:
        if (isSetter) (reference as KMutableProperty<*>).setter.annotations else reference.annotations
    override val returnType: KType get() {
        val token = requireNotNull(signature.arguments.last().type)
        return if (hasMarkedReturn && fullReferences) reference.returnType else token
    }
    internal fun invoke(args: Arguments, caller: Arguments?): Any? {
        if (checkedBody) return try {
            body(args)
        } catch (bad: IllegalArgumentException) {
            initializeOwner()
            throw bad
        }
        // Java callers can alias their vararg array from inside a throwing target.
        // Keep short calls in locals. Only longer borrowed arrays need eager validation.
        val checkBefore = args.size > 3 && args === caller
        if (checkBefore) validateArguments(args)
        // Direct bounds checks avoid verifying the stdlib's array utilities on the first call.
        val first = if (args.isNotEmpty()) args[0] else null
        val second = if (args.size > 1) args[1] else null
        val third = if (args.size > 2) args[2] else null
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
        return invocationFailure(cause, if (cause is Error) initializationOwner()?.kotlin else null)
    }

    private fun initializationOwner(): Class<*>? =
        if (isConstructor || isStatic) (container as? ClassBasedDeclarationContainer)?.jClass else null

    // Reflection enters the owner after binding but before converting supplied arguments.
    // A valid new or invokestatic already does this. A rejected conversion needs an explicit check.
    internal fun initializeOwner() {
        initialize(initializationOwner() ?: return)
    }

    override fun dispatch(args: Arguments, continuation: Continuation<Any?>?): Any? =
        invoke(positional(args, continuation, null), args)

    override fun <P> dispatchBy(
        args: Map<P, Any?>, keys: List<P>, continuation: Continuation<Any?>?, useOverrideDefaults: Boolean,
    ): Any? =
        named(args, keys, continuation, null, useOverrideDefaults)

    override fun call(vararg args: Any?): Any? = invoke(unboundArguments(args), args)
    override fun callBy(args: Map<KParameter, Any?>): Any? = dispatchBy(args, parameters, null, useOverrideDefaults = true)
}
