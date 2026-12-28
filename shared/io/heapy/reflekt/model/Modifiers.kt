package io.heapy.reflekt.model

import kotlin.reflect.KParameter
import kotlin.reflect.KVisibility

/** Wire values are explicit. Reordering source declarations must never change generated indexes. */
@JvmInline
public value class ClassModifiers internal constructor(internal val bits: Int) {
    public fun has(mask: Int): Boolean = bits and mask != 0
}

/** Frozen declarations expose these flags directly through KFunction. */
internal open class FunctionModifiers(@JvmField val bits: Int) {
    val isPublic get() = bits and FUNCTION_VISIBILITY_MASK == FUNCTION_PUBLIC
    val visibility get() = when (bits and FUNCTION_VISIBILITY_MASK) {
        FUNCTION_PUBLIC -> KVisibility.PUBLIC
        FUNCTION_PROTECTED -> KVisibility.PROTECTED
        FUNCTION_INTERNAL -> KVisibility.INTERNAL
        else -> KVisibility.PRIVATE
    }
    val isFinal get() = has(FUNCTION_FINAL)
    val isOpen get() = has(FUNCTION_OPEN)
    val isAbstract get() = has(FUNCTION_ABSTRACT)
    val isConstructor get() = has(FUNCTION_CONSTRUCTOR)

    // The mask stub of a protected JVM constructor is public. Its explicit entry stays protected.
    fun requiresAccess(defaults: Boolean): Boolean = when (bits and FUNCTION_VISIBILITY_MASK) {
        FUNCTION_PRIVATE -> true
        FUNCTION_PROTECTED -> !defaults || !isConstructor
        else -> false
    }

    val checkedBody get() = has(FUNCTION_CHECKED_BODY)
    val hasMarkedReturn get() = has(FUNCTION_MARKED_RETURN)
    val isPrimary get() = has(FUNCTION_PRIMARY)
    val isDeclared get() = has(FUNCTION_DECLARED)
    val isStatic get() = has(FUNCTION_STATIC)
    val delegatesDefaults get() = has(FUNCTION_DELEGATED_DEFAULTS)
    val isSetter get() = has(FUNCTION_SETTER)
    val isExtension get() = has(FUNCTION_EXTENSION)
    val isSuspend = has(FUNCTION_SUSPEND)
    val isInline get() = has(FUNCTION_INLINE)
    val isOperator get() = has(FUNCTION_OPERATOR)
    val isInfix get() = has(FUNCTION_INFIX)
    val isExternal get() = has(FUNCTION_EXTERNAL)
    val isLateinit get() = has(FUNCTION_LATEINIT)
    val isConst get() = has(FUNCTION_CONST)
    private fun has(mask: Int) = bits and mask != 0
}

/** The parameter row stores its modifier bits directly. Sharing these accessors needs no wrapper. */
internal open class ParameterModifiers(@JvmField val bits: Int) {
    @OptIn(ExperimentalContextParameters::class)
    val kind get() = when (bits and PARAMETER_KIND_MASK) {
        PARAMETER_INSTANCE -> KParameter.Kind.INSTANCE
        PARAMETER_EXTENSION -> KParameter.Kind.EXTENSION_RECEIVER
        PARAMETER_VALUE -> KParameter.Kind.VALUE
        PARAMETER_CONTEXT -> KParameter.Kind.CONTEXT
        else -> error("Invalid parameter kind")
    }
    val isOptional get() = bits and PARAMETER_OPTIONAL != 0
    val overrideDefault get() = bits and PARAMETER_OVERRIDE_DEFAULT != 0
    val objectReceiver get() = bits and PARAMETER_OBJECT_RECEIVER != 0
    val hasMarkedType get() = bits and PARAMETER_MARKED_TYPE != 0
    val anyErasure get() = bits and PARAMETER_ANY_ERASURE != 0
    val isVararg get() = bits and PARAMETER_VARARG != 0
}
