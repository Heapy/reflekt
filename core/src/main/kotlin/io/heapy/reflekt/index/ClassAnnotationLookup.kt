package io.heapy.reflekt.index

import io.heapy.reflekt.invocation.fullReferences
import io.heapy.reflekt.model.*
import java.lang.reflect.GenericArrayType
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.WildcardType
import kotlin.reflect.*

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
    if (flags.has(CLASS_ANNOTATION_MASK)) prepare(type, operation, flags, this)
}

internal fun TypeEntry.prepareDeclaration() {
    if (flags.has(CLASS_ANNOTATION_LOOKUP)) type.readHeader()
}

internal fun TypeEntry.prepareCallable(reference: KCallable<*>, boundProperty: Boolean) {
    prepareDeclaration()
    if (reference.name == "<init>") return
    val descriptor = boundProperty || !flags.has(CLASS_JVM_MEMBER_DISPATCH)
    if (flags.has(CLASS_INTERFACE_ANNOTATIONS)) {
        if (descriptor) type.readDescriptors() else type.walkParents()
    }
    if (flags.has(CLASS_SIGNATURE_ANNOTATIONS)) readSignatures(reference.name, descriptor && reference is KProperty<*>)
}

private fun prepare(type: KClass<*>, operation: ClassOperation, flags: ClassModifiers, entry: TypeEntry? = null) {
    if (flags.has(CLASS_ANNOTATION_LOOKUP)) type.readHeader()
    if (!operation.readsRelatedClasses) return
    val jvm = flags.has(CLASS_JVM_MEMBER_DISPATCH)
    if (flags.has(CLASS_INTERFACE_ANNOTATIONS)) type.readInterfaces(operation, jvm)
    if (flags.has(CLASS_SIGNATURE_ANNOTATIONS) && operation.readsSignatures(jvm))
        (entry ?: indexedEntry(type))?.readSignatures(null, if (jvm) false else null)
    if (flags.has(CLASS_NESTED_ANNOTATIONS) && operation.readsNestedClasses(jvm))
        type.readNested(operation.companionQuery)
}

// Descriptors resolve properties and functions separately. JVM lookup compares
// overloads of a name even on an unbound property, before filtering the list.
private fun TypeEntry.readSignatures(name: String?, property: Boolean?) {
    for (group in details.signatureHeaders ?: return) {
        if (property != null && group.property != property || name != null && group.name != name) continue
        for (type in group.types) type.readHeader()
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
    val nested = table?.nestedHeaders ?: java.declaredClasses.map { it.kotlin }
    for (child in nested) {
        child.readHeader()
        if (stopAtCompanion && child == table?.companionHeader) break
    }
}

// Descriptors resolve the arguments of each direct edge before the next
// interface, then follow each branch in declaration order.
private fun KClass<*>.readDescriptors() {
    val seen = hashSetOf<KClass<*>>()
    fun visit(type: KClass<*>) {
        if (!seen.add(type)) return
        val metadata = indexedEntry(type)?.details
        val parents = metadata?.superclasses ?: type.jvmParents(useMirror = false)
        val edges = metadata?.supertypes
        if (edges == null) type.java.readDescriptorEdges(parents)
        else for ((i, parent) in parents.withIndex()) {
            if (parent.java.isInterface) parent.readHeader()
            edges.getOrNull(i)?.readArguments()
        }
        for (parent in parents) visit(parent)
    }
    visit(this)
}

private fun KType.readArguments() {
    for (argument in arguments) {
        val token = argument.type ?: continue
        (token.classifier as? KClass<*>)?.readHeader()
        token.readArguments()
    }
}

// An excluded literal has no indexed KTypes. Match by raw class because a
// partial index can supply parents in a different order from Class.interfaces.
private fun Class<*>.readDescriptorEdges(parents: List<KClass<*>>) {
    val contracts = genericInterfaces
    for (parent in parents) {
        val edge = if (parent.java.isInterface) {
            parent.readHeader()
            contracts.firstOrNull { it is ParameterizedType && it.rawType == parent.java }
        } else genericSuperclass
        (edge as? ParameterizedType)?.readArguments()
    }
}

private fun ParameterizedType.readArguments() {
    for (argument in actualTypeArguments) argument.readArgument()
}

private fun Type.readArgument() {
    when (this) {
        is Class<*> -> if (isArray) componentType.readArgument() else kotlin.readHeader()
        is ParameterizedType -> {
            rawType.readArgument()
            readArguments()
        }
        is WildcardType -> (lowerBounds.firstOrNull() ?: upperBounds.firstOrNull())?.readArgument()
        is GenericArrayType -> genericComponentType.readArgument()
    }
}

private fun KClass<*>.jvmParents(useMirror: Boolean = true): List<KClass<*>> {
    val type = java
    val base = type.superclass
    val interfaces = type.interfaces
    // The JVM splits the class edge from the interfaces. A Kotlin mirror
    // can restore its position for classes supplied without a provider.
    val mixed = base != null && interfaces.isNotEmpty() && type.classLoader != null
    // Resolving a Full mirror reads *all* leading interfaces up front.
    if (mixed && useMirror && fullReferences) return type.kotlin.supertypes.mapNotNull { it.classifier as? KClass<*> }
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
    val parents = indexedEntry(this)?.details?.superclasses ?: jvmParents()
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
