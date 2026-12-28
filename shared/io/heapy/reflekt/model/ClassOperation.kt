package io.heapy.reflekt.model

/** The same selector determines literal emission, index completeness and dynamic resolution. */
public enum class ClassOperation(
    @JvmSynthetic @JvmField internal val functions: Boolean = false,
    @JvmSynthetic @JvmField internal val properties: Boolean = false,
    @JvmSynthetic @JvmField internal val declaredOnly: Boolean = false,
    @JvmSynthetic @JvmField internal val extensions: Boolean? = null,
    @JvmSynthetic @JvmField internal val modifier: Int = 0,
) {
    STATIC_FUNCTIONS(functions = true),
    STATIC_PROPERTIES(properties = true),
    IS_DATA(modifier = CLASS_DATA),
    IS_INNER(modifier = CLASS_INNER),
    IS_VALUE(modifier = CLASS_VALUE),
    IS_COMPANION(modifier = CLASS_COMPANION),
    IS_OPEN(modifier = CLASS_OPEN),
    IS_FINAL(modifier = CLASS_FINAL),
    IS_SEALED(modifier = CLASS_SEALED),
    IS_ABSTRACT(modifier = CLASS_ABSTRACT),
    IS_FUN(modifier = CLASS_FUN),
    VISIBILITY,
    OBJECT_INSTANCE,
    ANNOTATIONS,
    PRIMARY_CONSTRUCTOR,
    CONSTRUCTORS,
    CREATE_INSTANCE,
    MEMBERS(functions = true, properties = true),
    DECLARED_MEMBERS(functions = true, properties = true, declaredOnly = true),
    FUNCTIONS(functions = true),
    DECLARED_FUNCTIONS(functions = true, declaredOnly = true),
    MEMBER_PROPERTIES(properties = true, extensions = false),
    DECLARED_MEMBER_PROPERTIES(properties = true, declaredOnly = true, extensions = false),
    MEMBER_FUNCTIONS(functions = true, extensions = false),
    DECLARED_MEMBER_FUNCTIONS(functions = true, declaredOnly = true, extensions = false),
    MEMBER_EXTENSION_PROPERTIES(properties = true, extensions = true),
    DECLARED_MEMBER_EXTENSION_PROPERTIES(properties = true, declaredOnly = true, extensions = true),
    MEMBER_EXTENSION_FUNCTIONS(functions = true, extensions = true),
    DECLARED_MEMBER_EXTENSION_FUNCTIONS(functions = true, declaredOnly = true, extensions = true),
    TYPE_PARAMETERS,
    STAR_PROJECTED_TYPE,
    SUPERTYPES,
    ALL_SUPERTYPES,
    SUPERCLASSES,
    ALL_SUPERCLASSES,
    NESTED_CLASSES,
    SEALED_SUBCLASSES,
    COMPANION_OBJECT,
    COMPANION_OBJECT_INSTANCE;

    internal val statics get() = this == STATIC_FUNCTIONS || this == STATIC_PROPERTIES
    internal val selectsMembers get() = (functions || properties) && !statics
}

/** Empty collections and null values are valid results. Missing groups must fall back as a whole. */
@JvmInline
public value class Completeness internal constructor(internal val bits: Int = 0) {
    public val constructors: Boolean get() = has(COMPLETE_CONSTRUCTORS)
    public val primary: Boolean get() = has(COMPLETE_PRIMARY)
    public val companion: Boolean get() = has(COMPLETE_COMPANION)
    public val functions: Boolean get() = has(COMPLETE_FUNCTIONS)
    public val properties: Boolean get() = has(COMPLETE_PROPERTIES)
    public val statics: Boolean get() = has(COMPLETE_STATICS)
    public val members: Boolean get() = functions && properties
    /** Complete local rows may still be replaced by a fallback in a different loader. */
    public val stableMembers: Boolean get() = members && !has(UNINDEXED_PARENT)
    internal fun covers(selection: ClassOperation, fallback: Boolean) =
        (!fallback || selection.declaredOnly) &&
            (!selection.functions || functions || selection.declaredOnly && has(COMPLETE_DECLARED_FUNCTIONS)) &&
            (!selection.properties || properties || selection.declaredOnly && has(COMPLETE_DECLARED_PROPERTIES))

    private fun has(mask: Int) = bits and mask != 0
}
