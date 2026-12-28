package io.heapy.reflekt.model

import io.heapy.reflekt.model.ClassOperation.*

// Source names and storage decisions are consumed by the emitter and its contract tests.
internal val ClassOperation.kotlinName: String get() = when (this) {
    STATIC_FUNCTIONS -> "staticFunctions"
    STATIC_PROPERTIES -> "staticProperties"
    IS_DATA -> "isData"
    IS_INNER -> "isInner"
    IS_VALUE -> "isValue"
    IS_COMPANION -> "isCompanion"
    IS_OPEN -> "isOpen"
    IS_FINAL -> "isFinal"
    IS_SEALED -> "isSealed"
    IS_ABSTRACT -> "isAbstract"
    IS_FUN -> "isFun"
    VISIBILITY -> "visibility"
    OBJECT_INSTANCE -> "objectInstance"
    ANNOTATIONS -> "annotations"
    PRIMARY_CONSTRUCTOR -> "primaryConstructor"
    CONSTRUCTORS -> "constructors"
    CREATE_INSTANCE -> "createInstance"
    MEMBERS -> "members"
    DECLARED_MEMBERS -> "declaredMembers"
    FUNCTIONS -> "functions"
    DECLARED_FUNCTIONS -> "declaredFunctions"
    MEMBER_PROPERTIES -> "memberProperties"
    DECLARED_MEMBER_PROPERTIES -> "declaredMemberProperties"
    MEMBER_FUNCTIONS -> "memberFunctions"
    DECLARED_MEMBER_FUNCTIONS -> "declaredMemberFunctions"
    MEMBER_EXTENSION_PROPERTIES -> "memberExtensionProperties"
    DECLARED_MEMBER_EXTENSION_PROPERTIES -> "declaredMemberExtensionProperties"
    MEMBER_EXTENSION_FUNCTIONS -> "memberExtensionFunctions"
    DECLARED_MEMBER_EXTENSION_FUNCTIONS -> "declaredMemberExtensionFunctions"
    TYPE_PARAMETERS -> "typeParameters"
    STAR_PROJECTED_TYPE -> "starProjectedType"
    SUPERTYPES -> "supertypes"
    ALL_SUPERTYPES -> "allSupertypes"
    SUPERCLASSES -> "superclasses"
    ALL_SUPERCLASSES -> "allSuperclasses"
    NESTED_CLASSES -> "nestedClasses"
    SEALED_SUBCLASSES -> "sealedSubclasses"
    COMPANION_OBJECT -> "companionObject"
    COMPANION_OBJECT_INSTANCE -> "companionObjectInstance"
}

internal val ClassOperation.stored: Boolean get() = when (this) {
    ANNOTATIONS, TYPE_PARAMETERS, STAR_PROJECTED_TYPE, SUPERTYPES, ALL_SUPERTYPES,
    SUPERCLASSES, ALL_SUPERCLASSES, NESTED_CLASSES, SEALED_SUBCLASSES, COMPANION_OBJECT -> true
    else -> false
}

internal val ClassOperation.emittedByMembers: Boolean get() = when (this) {
    PRIMARY_CONSTRUCTOR, CONSTRUCTORS, COMPANION_OBJECT_INSTANCE -> true
    else -> stored || selectsMembers
}
