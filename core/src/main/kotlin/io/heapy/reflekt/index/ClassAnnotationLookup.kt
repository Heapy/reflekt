package io.heapy.reflekt.index

import io.heapy.reflekt.model.*
import kotlin.reflect.KClass

// Full reads kotlin.Metadata before resolving a class. The JVM parses the entire
// annotation table at that point, including defaults and the superclass chain.
// Only the side effects matter here. Values still come from generated readers.
private fun KClass<*>.readHeader() {
    java.getAnnotation(Metadata::class.java)
}

/** A specialized literal can bypass its index, including on an excluded class. */
public fun prepareClassQuery(type: KClass<*>, operation: ClassOperation, policy: Int) {
    prepare(type, operation, ClassModifiers(policy))
}

internal fun TypeEntry.prepareQuery(operation: ClassOperation) {
    if (flags.has(CLASS_ANNOTATION_MASK)) prepare(type, operation, flags)
}

internal fun TypeEntry.prepareDeclaration() {
    if (flags.has(CLASS_ANNOTATION_LOOKUP)) type.readHeader()
}

internal fun TypeEntry.prepareCallable(constructor: Boolean, boundProperty: Boolean) {
    prepareDeclaration()
    if (!constructor && flags.has(CLASS_INTERFACE_ANNOTATIONS)) {
        if (boundProperty || !flags.has(CLASS_JVM_MEMBER_DISPATCH)) type.readDescriptors() else type.walkParents()
    }
}

private fun prepare(type: KClass<*>, operation: ClassOperation, flags: ClassModifiers) {
    if (flags.has(CLASS_ANNOTATION_LOOKUP)) type.readHeader()
    if (!operation.readsRelatedClasses) return
    val jvm = flags.has(CLASS_JVM_MEMBER_DISPATCH)
    if (flags.has(CLASS_INTERFACE_ANNOTATIONS)) type.readInterfaces(operation, jvm)
    if (flags.has(CLASS_NESTED_ANNOTATIONS)) {
        val companion = operation == ClassOperation.COMPANION_OBJECT || operation == ClassOperation.COMPANION_OBJECT_INSTANCE
        if (companion || !jvm && (operation.functions || operation.properties)) type.readNested(companion)
    }
}

private fun KClass<*>.readInterfaces(operation: ClassOperation, jvm: Boolean) {
    when (operation) {
        ClassOperation.ALL_SUPERCLASSES, ClassOperation.ALL_SUPERTYPES -> walkParents()
        ClassOperation.SUPERTYPES, ClassOperation.SUPERCLASSES -> directParents()
        ClassOperation.COMPANION_OBJECT, ClassOperation.COMPANION_OBJECT_INSTANCE -> Unit
        else -> if (!jvm) readDescriptors() else if (!operation.declaredOnly) walkParents()
    }
}

private fun KClass<*>.readNested(stopAtCompanion: Boolean) {
    val table = indexedEntry(this)?.details
    val nested = table?.nestedClasses ?: java.declaredClasses.map { it.kotlin }
    for (child in nested) {
        child.readHeader()
        if (stopAtCompanion && child == table?.companionObject) break
    }
}

// Descriptor resolution discovers the direct interfaces before examining their parents.
private fun KClass<*>.readDescriptors() {
    val seen = hashSetOf<Class<*>>()
    fun visit(type: Class<*>) {
        if (!seen.add(type)) return
        val interfaces = type.interfaces
        for (parent in interfaces) parent.kotlin.readHeader()
        for (parent in interfaces) visit(parent)
        type.superclass?.let(::visit)
    }
    visit(java)
}

// Full inspects the leading interfaces while deciding whether to supply implicit Any.
private fun KClass<*>.directParents(): List<KClass<*>> {
    val parents = indexedEntry(this)?.details?.superclasses ?: buildList {
        java.superclass?.let { add(it.kotlin) }
        java.interfaces.forEach { add(it.kotlin) }
    }
    for (parent in parents) {
        if (!parent.java.isInterface) break
        parent.readHeader()
    }
    return parents
}

internal fun TypeEntry.prepareSubclass(target: KClass<*>) {
    prepareDeclaration()
    if (flags.has(CLASS_INTERFACE_ANNOTATIONS)) type.walkParents(target)
}

private fun KClass<*>.walkParents(target: KClass<*>? = null) {
    val seen = HashSet<KClass<*>>()
    fun visit(type: KClass<*>): Boolean {
        if (type == target) return true
        if (!seen.add(type)) return false
        type.readHeader()
        for (parent in type.directParents()) if (visit(parent)) return true
        return false
    }
    visit(this)
}
