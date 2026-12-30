package io.heapy.reflekt.resolution

import io.heapy.reflekt.model.*
import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.index.indexedEntry
import io.heapy.reflekt.index.prepareDeclaration
import io.heapy.reflekt.index.prepareQuery
import io.heapy.reflekt.metadata.ClassMetadata
import io.heapy.reflekt.selection.Unavailable
import io.heapy.reflekt.types.allSuperclasses
import io.heapy.reflekt.types.allSupertypes
import kotlin.reflect.*

/** Frozen constructor calls can use their compiled target if the dependency has no provider.
 * Once the provider owns selection, a partial constructor table cannot establish uniqueness. */
public fun linkedConstructorOwner(type: KClass<*>): TypeEntry? {
    val entry = indexedEntry(type) ?: return null
    entry.prepareQuery(ClassOperation.CONSTRUCTORS)
    if (!entry.has(CLASS_INNER or CLASS_ABSTRACT or CLASS_SEALED) && !entry.constructorDetails.knowsConstructors)
        throw LinkageError("Incomplete Reflekt constructor metadata for $type")
    return entry
}

public fun TypeEntry.readClassFlag(flag: Int): Boolean {
    prepareDeclaration()
    return has(flag)
}

public fun TypeEntry.resolve(operation: ClassOperation): Any? {
    prepareQuery(operation)
    if (operation.modifier != 0) return has(operation)
    if (operation.statics && !has(CLASS_ENUM)) return emptyList<Nothing>()
    if (operation.functions || operation.properties) return selectMembers(operation) ?: Unavailable
    return when {
        operation == ClassOperation.VISIBILITY -> KVisibility.PUBLIC
        operation == ClassOperation.OBJECT_INSTANCE -> instance?.invoke()
        operation == ClassOperation.COMPANION_OBJECT_INSTANCE -> {
            if (!details.knowsCompanion) return Unavailable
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
        if (!table.metadata.knowsConstructors) return Unavailable
        val constructor = table.optionalConstructor()
        if (constructor != null) return constructor.callBy(emptyMap())
    }
    throw IllegalArgumentException("Expected one constructor with no required parameters for $type")
}

private fun ClassMetadata.fact(operation: ClassOperation): Any? {
    if (operation == ClassOperation.COMPANION_OBJECT) return if (knowsCompanion) companionObject else Unavailable
    return when {
        operation == ClassOperation.ANNOTATIONS -> annotations
        operation == ClassOperation.SUPERCLASSES -> superclasses
        operation == ClassOperation.ALL_SUPERCLASSES -> allSuperclasses
        operation == ClassOperation.SUPERTYPES -> supertypes
        operation == ClassOperation.ALL_SUPERTYPES -> allSupertypes
        operation == ClassOperation.STAR_PROJECTED_TYPE -> starProjectedType
        operation == ClassOperation.TYPE_PARAMETERS -> typeParameters
        operation == ClassOperation.NESTED_CLASSES -> nestedClasses
        operation == ClassOperation.SEALED_SUBCLASSES -> sealedSubclasses
        else -> error("No resolver for $operation")
    } ?: Unavailable
}

/** Only unambiguous public declarations can bypass enumeration without a new access grant. */
public fun TypeEntry.uniqueMember(name: String, invoke: Boolean): KCallable<*>? {
    prepareQuery(ClassOperation.MEMBERS)
    val result = unique(name)
    if (result != null) return if (invoke) result else result.reference
    val handle = members.restricted(name) ?: return null
    return if (invoke) indexedCallable(handle) else handle
}

public fun TypeEntry.uniqueConstructor(invoke: Boolean): KFunction<*>? {
    prepareQuery(ClassOperation.CONSTRUCTORS)
    val result = constructors.single ?: return null
    return if (invoke) result else result.reference as KFunction<*>
}
