@file:Suppress("NO_REFLECTION_IN_CLASS_PATH", "UNCHECKED_CAST")

package io.heapy.reflekt.lite

import io.heapy.reflekt.index.ClassCache
import io.heapy.reflekt.index.indexedEntry
import io.heapy.reflekt.index.indexedLookup
import io.heapy.reflekt.runtime.*
import kotlin.jvm.internal.Reflection
import kotlin.reflect.*
import kotlinx.reflect.lite.KCallable as LiteCallable
import kotlinx.reflect.lite.KClass as LiteClass
import kotlinx.reflect.lite.KFunction as LiteFunction
import kotlinx.reflect.lite.KPackage as LitePackage
import kotlinx.reflect.lite.full.callSuspend as originalSuspend
import kotlinx.reflect.lite.full.isAccessible as originalAccessible
import kotlinx.reflect.lite.full.primaryConstructor as originalPrimary
import kotlinx.reflect.lite.jvm.companionObject as originalCompanion
import kotlinx.reflect.lite.jvm.kotlin as originalClass
import kotlinx.reflect.lite.jvm.kotlinPackage as originalPackage

// The adapter points back to the class. Store it on that class so unloading a plugin frees both.
private object Adapters : ClassCache<IndexedClass<*>?>() {
    override fun compute(type: Class<*>): IndexedClass<*>? {
        val source = type.kotlin
        return indexedEntry(source)?.let { IndexedClass(source, it) }
    }
}

public fun <T : Any> liteClass(type: Class<T>): LiteClass<T> {
    // Core owns the directory's miss policy. A dynamic provider can appear after
    // this lookup, so only ask ClassCache to publish an adapter for a known entry.
    if (indexedEntry(type.kotlin) == null) return type.originalClass
    return Adapters.get(type) as? LiteClass<T> ?: type.originalClass
}

public fun <T : Any> litePackage(type: Class<T>): LitePackage<T> = indexedPackage(type) ?: type.originalPackage

internal fun <T : Any> indexedPackage(type: Class<T>): LitePackage<T>? {
    val functions = indexedLookup(type).completeFacades[Reflection.getOrCreateKotlinPackage(type)] ?: return null
    return object : LitePackage<T> {
        override val members get() = functions.map { FunctionAdapter(it, type) }
    }
}

public fun <T : Any> litePrimary(type: LiteClass<T>): LiteFunction<T>? =
    if (type is IndexedClass<T>) type.primary else type.originalPrimary

public fun liteCompanion(type: kotlinx.reflect.lite.KDeclarationContainer): LiteClass<*>? =
    if (type is IndexedClass<*>) type.nestedClasses.firstOrNull { it.isCompanion } else type.originalCompanion

public fun liteSingleMember(type: LiteClass<*>, name: String): LiteCallable<*> {
    if (type is IndexedClass<*>) type.named(name)?.let { return it }
    return type.members.single { it.name == name }
}

public suspend fun <R> liteCallSuspend(value: LiteCallable<R>, vararg args: Any?): R =
    if (value is CallableAdapter<R>) indexedCallSuspend(value.original, *args) else value.originalSuspend(*args)

public fun liteAccessible(value: LiteCallable<*>): Boolean =
    if (value is CallableAdapter<*>) value.accessible else value.originalAccessible

public fun setLiteAccessible(value: LiteCallable<*>, enabled: Boolean) {
    if (value is CallableAdapter<*>) value.accessible = enabled else value.originalAccessible = enabled
}
