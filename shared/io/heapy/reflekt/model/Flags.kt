package io.heapy.reflekt.model

import kotlin.reflect.KParameter

// Wire values are explicit. Reordering source declarations must never change generated indexes.
internal const val FUNCTION_PUBLIC = 0
internal const val FUNCTION_PROTECTED = 1
internal const val FUNCTION_INTERNAL = 2
internal const val FUNCTION_PRIVATE = 3
internal const val FUNCTION_VISIBILITY_MASK = 3
internal const val FUNCTION_FINAL = 1 shl 2
internal const val FUNCTION_OPEN = 1 shl 3
internal const val FUNCTION_ABSTRACT = 1 shl 4
internal const val FUNCTION_CONSTRUCTOR = 1 shl 5
internal const val FUNCTION_PRIMARY = 1 shl 6
internal const val FUNCTION_DECLARED = 1 shl 7
internal const val FUNCTION_SETTER = 1 shl 8
internal const val FUNCTION_EXTENSION = 1 shl 9
internal const val FUNCTION_SUSPEND = 1 shl 10
internal const val FUNCTION_INLINE = 1 shl 11
internal const val FUNCTION_OPERATOR = 1 shl 12
internal const val FUNCTION_INFIX = 1 shl 13
internal const val FUNCTION_EXTERNAL = 1 shl 14
internal const val FUNCTION_LATEINIT = 1 shl 15
internal const val FUNCTION_CONST = 1 shl 16
internal const val FUNCTION_STATIC = 1 shl 17
internal const val FUNCTION_DELEGATED_DEFAULTS = 1 shl 18
internal const val FUNCTION_FIELD = 1 shl 19
internal const val FUNCTION_GETTER_METHOD = 1 shl 20
internal const val FUNCTION_SETTER_METHOD = 1 shl 21
internal const val FUNCTION_MARKED_RETURN = 1 shl 22
internal const val FUNCTION_CHECKED_BODY = 1 shl 23
// Kotlin serializes a method annotation flag even when every annotation has binary retention.
internal const val FUNCTION_METHOD_ANNOTATIONS = 1 shl 24
// A synthetic JVM bridge belongs to the consuming class and keeps its annotation payload.
internal const val FUNCTION_INHERITED_BRIDGE = 1 shl 25
internal const val FUNCTION_INTERNAL_GETTER = 1 shl 26
// The provider permits scalar dispatch after binding. Older pairs can override the array entry.
internal const val FUNCTION_PAIR_BODY = 1 shl 27
// Bit 28 is reserved for the runtime's unboxing check. Static JVM callers can
// inspect the declaration's annotations even when every argument is supplied.
internal const val FUNCTION_CALL_ANNOTATIONS = 1 shl 29
// Preparing the JVM caller inspects signature classifiers for value classes.
internal const val FUNCTION_CALL_HEADERS = 1 shl 30
internal const val FUNCTION_ACCESS_MASK = FUNCTION_FIELD or FUNCTION_GETTER_METHOD or FUNCTION_SETTER_METHOD

// Descriptor-based Full inherits operator and infix from every overridden function.
// Full 2.5 additionally combines inline and external across an intersection.
internal fun intersectionMask(jvmDispatch: Boolean): Int = FUNCTION_OPERATOR or FUNCTION_INFIX or
    if (jvmDispatch) FUNCTION_INLINE or FUNCTION_EXTERNAL else 0

public const val CLASS_DATA: Int = 1
public const val CLASS_INNER: Int = 1 shl 1
public const val CLASS_VALUE: Int = 1 shl 2
public const val CLASS_COMPANION: Int = 1 shl 3
public const val CLASS_OPEN: Int = 1 shl 4
public const val CLASS_FINAL: Int = 1 shl 5
public const val CLASS_SEALED: Int = 1 shl 6
public const val CLASS_ABSTRACT: Int = 1 shl 7
public const val CLASS_FUN: Int = 1 shl 8
public const val CLASS_CONCRETE: Int = 1 shl 9
public const val CLASS_OBJECT: Int = 1 shl 10
public const val CLASS_ENUM: Int = 1 shl 11
internal const val CLASS_LINK_MEMBERS = 1 shl 12
internal const val CLASS_MARKER_INTERFACES = 1 shl 13
public const val CLASS_IMPLICIT_ANY: Int = 1 shl 14
// Abstract owners carry the outcome of zero-argument selection without an illegal new instruction.
internal const val CLASS_ABSTRACT_CREATOR = 1 shl 15
internal const val CLASS_INACCESSIBLE_CREATOR = 1 shl 16
// The consuming class selects the matching Full dispatch policy, even for mixed-version providers.
internal const val CLASS_JVM_MEMBER_DISPATCH = 1 shl 17
internal const val CLASS_SUBSTITUTE_VARIANCE = 1 shl 18
// Reading kotlin.Metadata can initialize enum defaults on the owner and its superclass chain.
internal const val CLASS_ANNOTATION_LOOKUP = 1 shl 19
internal const val CLASS_INTERFACE_ANNOTATIONS = 1 shl 20
internal const val CLASS_NESTED_ANNOTATIONS = 1 shl 21
internal const val CLASS_SIGNATURE_ANNOTATIONS = 1 shl 22
internal const val CLASS_ANNOTATION_MASK =
    CLASS_ANNOTATION_LOOKUP or CLASS_INTERFACE_ANNOTATIONS or CLASS_NESTED_ANNOTATIONS or CLASS_SIGNATURE_ANNOTATIONS

internal const val PARAMETER_INSTANCE = 0
internal const val PARAMETER_EXTENSION = 1
internal const val PARAMETER_VALUE = 2
internal const val PARAMETER_CONTEXT = 3
internal const val PARAMETER_KIND_MASK = 3
internal const val PARAMETER_OPTIONAL = 1 shl 2
internal const val PARAMETER_VARARG = 1 shl 3
internal const val PARAMETER_OVERRIDE_DEFAULT = 1 shl 4
internal const val PARAMETER_OBJECT_RECEIVER = 1 shl 5
internal const val PARAMETER_ANY_ERASURE = 1 shl 6
internal const val PARAMETER_MARKED_TYPE = 1 shl 7
internal const val PARAMETER_UNBOXES_VALUE = 1 shl 8
// Even a boxed value class skips JVM placeholder lookup when its argument is omitted.
internal const val PARAMETER_INLINE_DEFAULT = 1 shl 9

internal const val COMPLETE_CONSTRUCTORS = 1
internal const val COMPLETE_PRIMARY = 1 shl 1
internal const val COMPLETE_COMPANION = 1 shl 2
internal const val COMPLETE_FUNCTIONS = 1 shl 3
internal const val COMPLETE_PROPERTIES = 1 shl 4
internal const val COMPLETE_STATICS = 1 shl 5
// A backend can generate all declarations yet need inherited invokers from a parent's table.
internal const val DECLARED_SHIFT = 3
internal const val COMPLETE_DECLARED_FUNCTIONS = COMPLETE_FUNCTIONS shl DECLARED_SHIFT
internal const val COMPLETE_DECLARED_PROPERTIES = COMPLETE_PROPERTIES shl DECLARED_SHIFT
// Runtime-only. The compiler cannot see which ancestor providers will be installed.
internal const val UNINDEXED_PARENT = 1 shl 8
// The owner's own query is incomplete, but all inheritable declarations in this group were emitted.
internal const val INHERITABLE_SHIFT = 6

// A protected JVM constructor uses a public mask stub. Its explicit entry stays protected.
internal fun requiresAccess(bits: Int, defaults: Boolean): Boolean = when (bits and FUNCTION_VISIBILITY_MASK) {
    FUNCTION_PRIVATE -> true
    FUNCTION_PROTECTED -> !defaults || bits and FUNCTION_CONSTRUCTOR == 0
    else -> false
}

@OptIn(ExperimentalContextParameters::class)
internal fun parameterKind(bits: Int): KParameter.Kind = when (bits and PARAMETER_KIND_MASK) {
    PARAMETER_INSTANCE -> KParameter.Kind.INSTANCE
    PARAMETER_EXTENSION -> KParameter.Kind.EXTENSION_RECEIVER
    PARAMETER_VALUE -> KParameter.Kind.VALUE
    PARAMETER_CONTEXT -> KParameter.Kind.CONTEXT
    else -> error("Invalid parameter kind")
}
