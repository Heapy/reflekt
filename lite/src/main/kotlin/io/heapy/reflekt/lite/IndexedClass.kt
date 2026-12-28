@file:Suppress("NO_REFLECTION_IN_CLASS_PATH", "UNCHECKED_CAST")

package io.heapy.reflekt.lite

import io.heapy.reflekt.model.*
import io.heapy.reflekt.access.hasAccessGrant
import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.resolution.uniqueConstructor
import io.heapy.reflekt.resolution.uniqueMember
import io.heapy.reflekt.runtime.*
import io.heapy.reflekt.selection.uniqueNames
import java.util.Collections
import kotlin.reflect.*
import kotlinx.reflect.lite.KCallable as LiteCallable
import kotlinx.reflect.lite.KClass as LiteClass
import kotlinx.reflect.lite.KFunction as LiteFunction
import kotlinx.reflect.lite.KVisibility as LiteVisibility
import kotlinx.reflect.lite.full.primaryConstructor as originalPrimary
import kotlinx.reflect.lite.jvm.kotlin as originalClass

internal data class IndexedClass<T : Any>(val source: KClass<T>, private val entry: TypeEntry) : LiteClass<T> {
    private val details get() = entry.details
    // Metadata can wait on a class initializer that needs these same adapters. Publish outside monitors.
    private val sharedConstructors by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (!entry.constructorDetails.completeness.constructors) null
        else PublicAdapters({
            val single = entry.uniqueConstructor(invoke = false)
            if (single != null) listOf(single) else indexedConstructors(source)
        }) { FunctionAdapter(it as KFunction<T>) }
    }
    private fun originals() = indexedClassValue(source, ClassOperation.MEMBERS) as Collection<KCallable<*>>

    private val sharedMembers by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (details.completeness.stableMembers) PublicAdapters({ originals() }, ::adapt) else null
    }
    private val byName by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (sharedMembers == null) emptyMap() else uniqueNames(members, { it.name }) { member ->
            member.takeIf { it is CallableAdapter<*> && !hasAccessGrant(it.original) }
        }
    }
    fun named(name: String): LiteCallable<*>? =
        byName[name] ?: entry.uniqueMember(name, invoke = false)?.let(::adapt)

    private val native get() = source.java.originalClass
    override val simpleName get() = source.simpleName
    override val qualifiedName get() = source.qualifiedName
    override val visibility get() = LiteVisibility.PUBLIC
    override val isFinal get() = entry.has(ClassOperation.IS_FINAL)
    override val isOpen get() = entry.has(ClassOperation.IS_OPEN)
    override val isAbstract get() = entry.has(ClassOperation.IS_ABSTRACT)
    override val isSealed get() = entry.has(ClassOperation.IS_SEALED)
    override val isData get() = entry.has(ClassOperation.IS_DATA)
    override val isInner get() = entry.has(ClassOperation.IS_INNER)
    override val isCompanion get() = entry.has(ClassOperation.IS_COMPANION)
    override val isFun get() = entry.has(ClassOperation.IS_FUN)
    override val isValue get() = entry.has(ClassOperation.IS_VALUE)
    override val typeParameters get() = details.typeParameters
        ?.map(::TypeParameterAdapter) ?: native.typeParameters
    override val supertypes get() = details.supertypes?.let { types ->
        val declared = if (entry.has(CLASS_IMPLICIT_ANY)) types.size - 1 else types.size
        List(declared) { TypeAdapter(types[it]) }
    } ?: native.supertypes
    override val nestedClasses get() = details.nestedClasses
        ?.map { liteClass(it.java) } ?: native.nestedClasses
    override val sealedSubclasses get() = details.sealedSubclasses?.let { it as List<KClass<T>> }
        ?.map { liteClass(it.java) } ?: native.sealedSubclasses
    val primary: LiteFunction<T>? get() {
        if (!entry.constructorDetails.completeness.primary) return native.originalPrimary
        val ctor = indexedClassValue(source, ClassOperation.PRIMARY_CONSTRUCTOR) as KFunction<T>? ?: return null
        return FunctionAdapter(ctor)
    }
    @Volatile private var publicConstructors: Collection<LiteFunction<T>>? = null
    override val constructors: Collection<LiteFunction<T>> get() = publicConstructors ?: loadConstructors()

    private fun loadConstructors(): Collection<LiteFunction<T>> {
        val adapters = sharedConstructors
        val handles = adapters?.read() ?: return native.constructors
        // Cache only the published winner, never a private handle created for this read.
        if (adapters.complete) publicConstructors = handles
        return handles
    }

    override val members: Collection<LiteCallable<*>> get() {
        val shared = sharedMembers
        if (shared != null) return shared.read() ?: native.members
        if (!details.completeness.members) return native.members
        // The current loader can change the order, number and access policy of these handles.
        val current = originals()
        return buildList(current.size) {
            for (ref in current) add(adapt(ref) ?: return native.members)
        }
    }
}

private fun adapt(ref: KCallable<*>): LiteCallable<*>? = when (ref) {
    is KFunction<*> -> FunctionAdapter(ref)
    is KProperty<*> -> {
        val extension = when (ref) {
            is KProperty1<*, *> -> false
            is KProperty2<*, *, *> -> true
            else -> ref.parameters.any { it.kind == KParameter.Kind.EXTENSION_RECEIVER }
        }
        if (extension) {
            if (ref is KMutableProperty<*>) MutableExtensionAdapter(ref) else ExtensionAdapter(ref)
        } else if (ref is KMutableProperty<*>) MutableAdapter(ref) else PropertyAdapter(ref)
    }
    else -> null
}

// The core selection has stable ordering. Never publish a per-read grant in a shared adapter.
private class PublicAdapters<T : Any>(
    originals: () -> Collection<KCallable<*>>,
    private val adapter: (KCallable<*>) -> T?,
) {
    private val handles = originals().let { source ->
        val result = ArrayList<T?>(source.size)
        for (ref in source) result.add(if (hasAccessGrant(ref)) null else adapter(ref))
        Collections.unmodifiableList(result)
    }
    private val reload = if (null in handles) originals else null
    val complete get() = reload == null

    fun read(): List<T>? {
        val originals = reload ?: return handles as List<T>
        return buildList(handles.size) {
            for (ref in originals()) add(handles[size] ?: adapter(ref) ?: return null)
        }
    }
}
