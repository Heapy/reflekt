package io.heapy.reflekt

internal enum class MemberKind { MEMBERS, FUNCTIONS, PROPERTIES }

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
    IS_DATA("isData", modifier = ClassModifiers.DATA),
    IS_INNER("isInner", modifier = ClassModifiers.INNER),
    IS_VALUE("isValue", modifier = ClassModifiers.VALUE),
    IS_COMPANION("isCompanion", modifier = ClassModifiers.COMPANION),
    IS_OPEN("isOpen", modifier = ClassModifiers.OPEN),
    IS_FINAL("isFinal", modifier = ClassModifiers.FINAL),
    IS_SEALED("isSealed", modifier = ClassModifiers.SEALED),
    IS_ABSTRACT("isAbstract", modifier = ClassModifiers.ABSTRACT),
    IS_FUN("isFun", modifier = ClassModifiers.FUN),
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

    internal companion object {
        val fields = entries.filter { it.stored }
    }
}

/** Empty collections and null values are valid results. Missing groups must fall back as a whole. */
@JvmInline
public value class Completeness internal constructor(internal val bits: Int = 0) {
    public val constructors: Boolean get() = has(CONSTRUCTORS)
    public val primary: Boolean get() = has(PRIMARY)
    public val companion: Boolean get() = has(COMPANION)
    public val functions: Boolean get() = has(FUNCTIONS)
    public val properties: Boolean get() = has(PROPERTIES)
    public val statics: Boolean get() = has(STATICS)
    public val members: Boolean get() = functions && properties
    internal fun covers(selection: MemberKind) = when (selection) {
        MemberKind.MEMBERS -> members
        MemberKind.FUNCTIONS -> functions
        MemberKind.PROPERTIES -> properties
    }

    private fun has(mask: Int) = bits and mask != 0

    internal companion object {
        const val CONSTRUCTORS = 1
        const val PRIMARY = 1 shl 1
        const val COMPANION = 1 shl 2
        const val FUNCTIONS = 1 shl 3
        const val PROPERTIES = 1 shl 4
        const val STATICS = 1 shl 5
    }
}
