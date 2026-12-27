@file:Suppress("NO_REFLECTION_IN_CLASS_PATH", "UNCHECKED_CAST")

package io.heapy.reflekt.lite

import io.heapy.reflekt.access.hasAccessGrant
import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.model.ClassModifiers
import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.runtime.*
import io.heapy.reflekt.selection.uniqueNames
import kotlin.reflect.*
import kotlinx.reflect.lite.KCallable as LiteCallable
import kotlinx.reflect.lite.KClass as LiteClass
import kotlinx.reflect.lite.KFunction as LiteFunction
import kotlinx.reflect.lite.KVisibility as LiteVisibility
import kotlinx.reflect.lite.full.primaryConstructor as originalPrimary
import kotlinx.reflect.lite.jvm.kotlin as originalClass

internal data class IndexedClass<T : Any>(val source: KClass<T>, private val entry: TypeEntry) : LiteClass<T> {
    private val details get() = entry.details
    private val sharedConstructors by lazy {
        if (!entry.constructorDetails.completeness.constructors) null
        else PublicAdapters({ indexedConstructors(source) }) { FunctionAdapter(it as KFunction<T>) }
    }
    private val sharedMembers by lazy {
        if (!details.completeness.members) null
        else PublicAdapters({ indexedClassValue(source, ClassOperation.MEMBERS) as Collection<KCallable<*>> }, ::adapt)
    }
    val byName by lazy {
        uniqueNames(members, { it.name }) { member ->
            member.takeIf { it is CallableAdapter<*> && !hasAccessGrant(it.original) }
        }
    }
    private val native get() = source.java.originalClass
    override val simpleName get() = source.simpleName
    override val qualifiedName get() = source.qualifiedName
    override val visibility get() = LiteVisibility.PUBLIC
    override val isFinal get() = entry.has(ClassModifiers.FINAL)
    override val isOpen get() = entry.has(ClassModifiers.OPEN)
    override val isAbstract get() = entry.has(ClassModifiers.ABSTRACT)
    override val isSealed get() = entry.has(ClassModifiers.SEALED)
    override val isData get() = entry.has(ClassModifiers.DATA)
    override val isInner get() = entry.has(ClassModifiers.INNER)
    override val isCompanion get() = entry.has(ClassModifiers.COMPANION)
    override val isFun get() = entry.has(ClassModifiers.FUN)
    override val isValue get() = entry.has(ClassModifiers.VALUE)
    override val typeParameters get() = details.typeParameters
        ?.map(::TypeParameterAdapter) ?: native.typeParameters
    override val supertypes get() = details.supertypes?.map(::TypeAdapter) ?: native.supertypes
    override val nestedClasses get() = details.nestedClasses
        ?.map { liteClass(it.java) } ?: native.nestedClasses
    override val sealedSubclasses get() = details.sealedSubclasses?.let { it as List<KClass<T>> }
        ?.map { liteClass(it.java) } ?: native.sealedSubclasses
    val primary: LiteFunction<T>? get() {
        if (!entry.constructorDetails.completeness.primary) return native.originalPrimary
        val ctor = indexedClassValue(source, ClassOperation.PRIMARY_CONSTRUCTOR) as KFunction<T>? ?: return null
        return FunctionAdapter(ctor)
    }
    override val constructors: Collection<LiteFunction<T>> get() = sharedConstructors?.read() ?: native.constructors
    override val members: Collection<LiteCallable<*>> get() = sharedMembers?.read() ?: native.members
}

private fun adapt(ref: KCallable<*>): LiteCallable<*>? = when (ref) {
    is KFunction<*> -> FunctionAdapter(ref)
    is KMutableProperty1<*, *> -> MutableAdapter(ref as KMutableProperty1<Any?, Any?>)
    is KProperty1<*, *> -> PropertyAdapter(ref as KProperty1<Any?, Any?>)
    else -> null
}

// The core selection has stable ordering. Never publish a per-read grant in a shared adapter.
private class PublicAdapters<T : Any>(
    private val originals: () -> Collection<KCallable<*>>,
    private val adapter: (KCallable<*>) -> T?,
) {
    private val handles = buildList {
        for (ref in originals()) add(if (hasAccessGrant(ref)) null else adapter(ref))
    }
    private val complete = null !in handles

    fun read(): List<T>? {
        if (complete) return handles as List<T>
        return buildList(handles.size) {
            for (ref in originals()) add(handles[size] ?: adapter(ref) ?: return null)
        }
    }
}
