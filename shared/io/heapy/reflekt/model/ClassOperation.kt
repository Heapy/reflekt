package io.heapy.reflekt.model

/** The same selector determines literal emission, index completeness and dynamic resolution. */
public enum class ClassOperation(
    public val kotlinName: String,
    internal val functions: Boolean = false,
    internal val properties: Boolean = false,
    internal val declaredOnly: Boolean = false,
    internal val extensions: Boolean? = null,
    internal val modifier: Int = 0,
    internal val stored: Boolean = false,
    private val directCollection: Boolean = false,
) {
    STATIC_FUNCTIONS("staticFunctions", functions = true),
    STATIC_PROPERTIES("staticProperties", properties = true),
    IS_DATA("isData", modifier = CLASS_DATA),
    IS_INNER("isInner", modifier = CLASS_INNER),
    IS_VALUE("isValue", modifier = CLASS_VALUE),
    IS_COMPANION("isCompanion", modifier = CLASS_COMPANION),
    IS_OPEN("isOpen", modifier = CLASS_OPEN),
    IS_FINAL("isFinal", modifier = CLASS_FINAL),
    IS_SEALED("isSealed", modifier = CLASS_SEALED),
    IS_ABSTRACT("isAbstract", modifier = CLASS_ABSTRACT),
    IS_FUN("isFun", modifier = CLASS_FUN),
    VISIBILITY("visibility"),
    OBJECT_INSTANCE("objectInstance"),
    ANNOTATIONS("annotations", stored = true),
    PRIMARY_CONSTRUCTOR("primaryConstructor", directCollection = true),
    CONSTRUCTORS("constructors", directCollection = true),
    CREATE_INSTANCE("createInstance"),
    MEMBERS("members", functions = true, properties = true),
    DECLARED_MEMBERS("declaredMembers", functions = true, properties = true, declaredOnly = true),
    FUNCTIONS("functions", functions = true),
    DECLARED_FUNCTIONS("declaredFunctions", functions = true, declaredOnly = true),
    MEMBER_PROPERTIES("memberProperties", properties = true, extensions = false),
    DECLARED_MEMBER_PROPERTIES("declaredMemberProperties", properties = true, declaredOnly = true, extensions = false),
    MEMBER_FUNCTIONS("memberFunctions", functions = true, extensions = false),
    DECLARED_MEMBER_FUNCTIONS("declaredMemberFunctions", functions = true, declaredOnly = true, extensions = false),
    MEMBER_EXTENSION_PROPERTIES("memberExtensionProperties", properties = true, extensions = true),
    DECLARED_MEMBER_EXTENSION_PROPERTIES("declaredMemberExtensionProperties", properties = true, declaredOnly = true, extensions = true),
    MEMBER_EXTENSION_FUNCTIONS("memberExtensionFunctions", functions = true, extensions = true),
    DECLARED_MEMBER_EXTENSION_FUNCTIONS("declaredMemberExtensionFunctions", functions = true, declaredOnly = true, extensions = true),
    TYPE_PARAMETERS("typeParameters", stored = true),
    STAR_PROJECTED_TYPE("starProjectedType", stored = true),
    SUPERTYPES("supertypes", stored = true),
    ALL_SUPERTYPES("allSupertypes", stored = true),
    SUPERCLASSES("superclasses", stored = true),
    ALL_SUPERCLASSES("allSuperclasses", stored = true),
    NESTED_CLASSES("nestedClasses", stored = true),
    SEALED_SUBCLASSES("sealedSubclasses", stored = true),
    COMPANION_OBJECT("companionObject", stored = true),
    COMPANION_OBJECT_INSTANCE("companionObjectInstance", directCollection = true);

    internal val statics get() = this == STATIC_FUNCTIONS || this == STATIC_PROPERTIES
    internal val selectsMembers get() = (functions || properties) && !statics
    internal val emittedByMembers get() = stored || selectsMembers || directCollection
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
            (!selection.functions || functions) && (!selection.properties || properties)

    private fun has(mask: Int) = bits and mask != 0
}
