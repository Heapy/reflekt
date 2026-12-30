package io.heapy.reflekt.index

import io.heapy.reflekt.invocation.fullReferences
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
    if (flags.has(CLASS_NESTED_ANNOTATIONS) && operation.readsNestedClasses(jvm))
        type.readNested(operation.companionQuery)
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
    val nested = table?.nestedHeaders ?: java.declaredClasses.map { it.kotlin }
    for (child in nested) {
        child.readHeader()
        if (stopAtCompanion && child == table?.companionHeader) break
    }
}

// Descriptors load all direct interfaces, then follow each branch in declaration order.
private fun KClass<*>.readDescriptors() {
    val seen = hashSetOf<KClass<*>>()
    fun visit(type: KClass<*>) {
        if (!seen.add(type)) return
        val parents = type.parents()
        for (parent in parents) if (parent.java.isInterface) parent.readHeader()
        for (parent in parents) visit(parent)
    }
    visit(this)
}

private fun KClass<*>.parents(): List<KClass<*>> {
    indexedEntry(this)?.details?.superclasses?.let { return it }
    val type = java
    val base = type.superclass
    val interfaces = type.interfaces
    // The JVM splits the class edge from the interfaces. A Kotlin mirror
    // can restore its position for classes supplied without a provider.
    val mixed = base != null && interfaces.isNotEmpty() && type.classLoader != null
    if (mixed && fullReferences) return type.kotlin.supertypes.mapNotNull { it.classifier as? KClass<*> }
    return buildList {
        interfaces.forEach { add(it.kotlin) }
        if (base != null) {
            val position = when {
                mixed -> SuperclassPosition[type]
                base == Any::class.java -> size
                else -> 0
            }
            add(position, base.kotlin)
        }
    }
}

// Full inspects the leading interfaces while deciding whether to supply implicit Any.
private fun KClass<*>.directParents(): List<KClass<*>> {
    val parents = parents()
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

internal fun KClass<*>.prepareSubclass(target: KClass<*>) {
    val entry = indexedEntry(this)
    if (entry != null) entry.prepareSubclass(target)
    else if (java.classLoader != null) walkParents(target)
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
