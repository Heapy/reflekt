package io.heapy.reflekt.model

internal enum class MemberKind(val functions: Boolean, val properties: Boolean) {
    MEMBERS(true, true), FUNCTIONS(true, false), PROPERTIES(false, true),
}

/** The same selector determines literal emission, index completeness and dynamic resolution. */
public enum class ClassOperation(
    public val kotlinName: String,
    internal val selection: MemberKind? = null,
    internal val declaredOnly: Boolean = false,
    internal val extensions: Boolean? = null,
    internal val modifier: Int = 0,
    internal val stored: Boolean = false,
    private val directCollection: Boolean = false,
) {
    STATIC_FUNCTIONS("staticFunctions"),
    STATIC_PROPERTIES("staticProperties"),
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
    MEMBERS("members", MemberKind.MEMBERS),
    DECLARED_MEMBERS("declaredMembers", MemberKind.MEMBERS, declaredOnly = true),
    FUNCTIONS("functions", MemberKind.FUNCTIONS),
    DECLARED_FUNCTIONS("declaredFunctions", MemberKind.FUNCTIONS, declaredOnly = true),
    MEMBER_PROPERTIES("memberProperties", MemberKind.PROPERTIES, extensions = false),
    DECLARED_MEMBER_PROPERTIES("declaredMemberProperties", MemberKind.PROPERTIES, declaredOnly = true, extensions = false),
    MEMBER_FUNCTIONS("memberFunctions", MemberKind.FUNCTIONS, extensions = false),
    DECLARED_MEMBER_FUNCTIONS("declaredMemberFunctions", MemberKind.FUNCTIONS, declaredOnly = true, extensions = false),
    MEMBER_EXTENSION_PROPERTIES("memberExtensionProperties", MemberKind.PROPERTIES, extensions = true),
    DECLARED_MEMBER_EXTENSION_PROPERTIES("declaredMemberExtensionProperties", MemberKind.PROPERTIES, declaredOnly = true, extensions = true),
    MEMBER_EXTENSION_FUNCTIONS("memberExtensionFunctions", MemberKind.FUNCTIONS, extensions = true),
    DECLARED_MEMBER_EXTENSION_FUNCTIONS("declaredMemberExtensionFunctions", MemberKind.FUNCTIONS, declaredOnly = true, extensions = true),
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

    internal val emittedByMembers get() = stored || selection != null || directCollection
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
    internal fun covers(selection: MemberKind) =
        (!selection.functions || functions) && (!selection.properties || properties)

    private fun has(mask: Int) = bits and mask != 0
}
