package io.heapy.reflekt.resolution

import io.heapy.reflekt.model.*
import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.index.indexedEntry
import io.heapy.reflekt.metadata.ClassMetadata
import io.heapy.reflekt.selection.Unavailable
import io.heapy.reflekt.types.allSuperclasses
import io.heapy.reflekt.types.allSupertypes
import kotlin.reflect.*

/** Frozen constructor calls can use their compiled target if the dependency has no provider.
 * Once the provider owns selection, a partial constructor table cannot establish uniqueness. */
public fun linkedConstructorOwner(type: KClass<*>): TypeEntry? {
    val entry = indexedEntry(type) ?: return null
    if (!entry.has(CLASS_INNER or CLASS_ABSTRACT or CLASS_SEALED) && !entry.constructorDetails.completeness.constructors)
        throw LinkageError("Incomplete Reflekt constructor metadata for $type")
    return entry
}

public fun TypeEntry.resolve(operation: ClassOperation): Any? {
    if (operation.modifier != 0) return has(operation.modifier)
    if (operation.statics && !has(CLASS_ENUM)) return emptyList<Nothing>()
    if (operation.functions || operation.properties) return selectMembers(operation) ?: Unavailable
    return when {
        operation == ClassOperation.VISIBILITY -> KVisibility.PUBLIC
        operation == ClassOperation.OBJECT_INSTANCE -> instance?.invoke()
        operation == ClassOperation.COMPANION_OBJECT_INSTANCE -> {
            if (!details.completeness.companion) return Unavailable
            val companion = details.companionObject ?: return null
            val entry = indexedEntry(companion) ?: return Unavailable
            entry.instance?.invoke()
        }
        operation == ClassOperation.CREATE_INSTANCE -> create()
        operation == ClassOperation.PRIMARY_CONSTRUCTOR -> constructors.primary()
        operation == ClassOperation.CONSTRUCTORS -> constructors.all()
        else -> details.fact(operation)
    }
}

private fun TypeEntry.create(): Any? {
    // An inner constructor needs its outer instance. Abstract owners have no executable table.
    if (has(CLASS_ABSTRACT or CLASS_SEALED)) {
        if (has(CLASS_INACCESSIBLE_CREATOR)) throw IllegalAccessException("Cannot access the constructor of $type")
        if (has(CLASS_ABSTRACT_CREATOR)) throw InstantiationException()
    } else if (!has(CLASS_INNER)) {
        val table = constructors
        if (!table.metadata.completeness.constructors) return Unavailable
        table.optionalConstructor()?.let { return it.callBy(emptyMap()) }
    }
    throw IllegalArgumentException("Expected one constructor with no required parameters for $type")
}

private fun ClassMetadata.fact(operation: ClassOperation): Any? = when {
    operation == ClassOperation.COMPANION_OBJECT -> if (completeness.companion) companionObject else Unavailable
    operation == ClassOperation.ANNOTATIONS -> annotations ?: Unavailable
    operation == ClassOperation.SUPERCLASSES -> superclasses ?: Unavailable
    operation == ClassOperation.ALL_SUPERCLASSES -> allSuperclasses ?: Unavailable
    operation == ClassOperation.SUPERTYPES -> supertypes ?: Unavailable
    operation == ClassOperation.ALL_SUPERTYPES -> allSupertypes ?: Unavailable
    operation == ClassOperation.STAR_PROJECTED_TYPE -> starProjectedType ?: Unavailable
    operation == ClassOperation.TYPE_PARAMETERS -> typeParameters ?: Unavailable
    operation == ClassOperation.NESTED_CLASSES -> nestedClasses ?: Unavailable
    operation == ClassOperation.SEALED_SUBCLASSES -> sealedSubclasses ?: Unavailable
    else -> error("No resolver for $operation")
}

/** Only unambiguous public declarations can bypass enumeration without a new access grant. */
public fun TypeEntry.uniqueMember(name: String, invoke: Boolean): KCallable<*>? {
    val result = unique(name) ?: return restrictedMember(name, invoke)
    return if (invoke) result else result.reference
}

private fun TypeEntry.restrictedMember(name: String, invoke: Boolean): KCallable<*>? {
    val handle = members.restricted(name) ?: return null
    return if (invoke) indexedCallable(handle) else handle
}

public fun TypeEntry.uniqueConstructor(invoke: Boolean): KFunction<*>? {
    val result = constructors.single ?: return null
    return if (invoke) result else result.reference as KFunction<*>
}
