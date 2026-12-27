package io.heapy.reflekt.resolution

import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.index.indexedEntry
import io.heapy.reflekt.metadata.ClassMetadata
import io.heapy.reflekt.model.ClassModifiers
import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.model.MemberKind
import io.heapy.reflekt.selection.Unavailable
import io.heapy.reflekt.types.allSuperclasses
import io.heapy.reflekt.types.allSupertypes
import kotlin.reflect.KVisibility

public fun TypeEntry.resolve(operation: ClassOperation): Any? {
    if (operation.modifier != 0) return has(operation.modifier)
    operation.selection?.let { return members.select(operation, it) ?: Unavailable }
    return when (operation) {
        ClassOperation.STATIC_FUNCTIONS, ClassOperation.STATIC_PROPERTIES -> {
            if (!has(ClassModifiers.ENUM)) return emptyList<Nothing>()
            val kind = if (operation == ClassOperation.STATIC_FUNCTIONS) MemberKind.FUNCTIONS else MemberKind.PROPERTIES
            members.select(operation, kind) ?: Unavailable
        }
        ClassOperation.VISIBILITY -> KVisibility.PUBLIC
        ClassOperation.OBJECT_INSTANCE -> instance?.invoke()
        ClassOperation.COMPANION_OBJECT_INSTANCE -> {
            if (!details.completeness.companion) return Unavailable
            val companion = details.companionObject ?: return null
            val entry = indexedEntry(companion) ?: return Unavailable
            entry.instance?.invoke()
        }
        ClassOperation.CREATE_INSTANCE -> constructors.create(type)
        ClassOperation.PRIMARY_CONSTRUCTOR -> constructors.primary()
        ClassOperation.CONSTRUCTORS -> constructors.all()
        else -> details.fact(operation)
    }
}

private fun ClassMetadata.fact(operation: ClassOperation): Any? = when (operation) {
    ClassOperation.COMPANION_OBJECT -> if (completeness.companion) companionObject else Unavailable
    ClassOperation.ANNOTATIONS -> annotations ?: Unavailable
    ClassOperation.SUPERCLASSES -> superclasses ?: Unavailable
    ClassOperation.ALL_SUPERCLASSES -> allSuperclasses ?: Unavailable
    ClassOperation.SUPERTYPES -> supertypes ?: Unavailable
    ClassOperation.ALL_SUPERTYPES -> allSupertypes ?: Unavailable
    ClassOperation.STAR_PROJECTED_TYPE -> starProjectedType ?: Unavailable
    ClassOperation.TYPE_PARAMETERS -> typeParameters ?: Unavailable
    ClassOperation.NESTED_CLASSES -> nestedClasses ?: Unavailable
    ClassOperation.SEALED_SUBCLASSES -> sealedSubclasses ?: Unavailable
    else -> error("No resolver for $operation")
}
