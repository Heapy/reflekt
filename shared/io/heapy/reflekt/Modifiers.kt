package io.heapy.reflekt

import kotlin.reflect.KParameter
import kotlin.reflect.KVisibility

/** Wire values are explicit. Reordering source declarations must never change generated indexes. */
@JvmInline
public value class ClassModifiers internal constructor(internal val bits: Int) {
    fun has(mask: Int) = bits and mask != 0

    companion object {
        const val DATA = 1
        const val INNER = 1 shl 1
        const val VALUE = 1 shl 2
        const val COMPANION = 1 shl 3
        const val OPEN = 1 shl 4
        const val FINAL = 1 shl 5
        const val SEALED = 1 shl 6
        const val ABSTRACT = 1 shl 7
        const val FUN = 1 shl 8
        const val CONCRETE = 1 shl 9
        const val OBJECT = 1 shl 10
        const val ENUM = 1 shl 11
    }
}

@JvmInline
internal value class FunctionModifiers(val bits: Int) {
    val visibility get() = when (bits and VISIBILITY_MASK) {
        PUBLIC -> KVisibility.PUBLIC
        PROTECTED -> KVisibility.PROTECTED
        INTERNAL -> KVisibility.INTERNAL
        else -> KVisibility.PRIVATE
    }
    val isFinal get() = has(FINAL)
    val isOpen get() = has(OPEN)
    val isAbstract get() = has(ABSTRACT)
    val isConstructor get() = has(CONSTRUCTOR)
    val isPrimary get() = has(PRIMARY)
    val isDeclared get() = has(DECLARED)
    val isStatic get() = has(STATIC)
    val isSetter get() = has(SETTER)
    val isExtension get() = has(EXTENSION)
    val isSuspend get() = has(SUSPEND)
    val isInline get() = has(INLINE)
    val isOperator get() = has(OPERATOR)
    val isInfix get() = has(INFIX)
    val isExternal get() = has(EXTERNAL)
    val isLateinit get() = has(LATEINIT)
    val isConst get() = has(CONST)
    private fun has(mask: Int) = bits and mask != 0

    companion object {
        const val PUBLIC = 0
        const val PROTECTED = 1
        const val INTERNAL = 2
        const val PRIVATE = 3
        private const val VISIBILITY_MASK = 3
        const val FINAL = 1 shl 2
        const val OPEN = 1 shl 3
        const val ABSTRACT = 1 shl 4
        const val CONSTRUCTOR = 1 shl 5
        const val PRIMARY = 1 shl 6
        const val DECLARED = 1 shl 7
        const val SETTER = 1 shl 8
        const val EXTENSION = 1 shl 9
        const val SUSPEND = 1 shl 10
        const val INLINE = 1 shl 11
        const val OPERATOR = 1 shl 12
        const val INFIX = 1 shl 13
        const val EXTERNAL = 1 shl 14
        const val LATEINIT = 1 shl 15
        const val CONST = 1 shl 16
        const val STATIC = 1 shl 17
    }
}

@JvmInline
internal value class ParameterModifiers(val bits: Int) {
    val kind get() = when (bits and KIND_MASK) {
        INSTANCE -> KParameter.Kind.INSTANCE
        EXTENSION -> KParameter.Kind.EXTENSION_RECEIVER
        VALUE -> KParameter.Kind.VALUE
        else -> error("Invalid parameter kind")
    }
    val isOptional get() = bits and OPTIONAL != 0
    val isVararg get() = bits and VARARG != 0

    companion object {
        const val INSTANCE = 0
        const val EXTENSION = 1
        const val VALUE = 2
        private const val KIND_MASK = 3
        const val OPTIONAL = 1 shl 2
        const val VARARG = 1 shl 3
    }
}
