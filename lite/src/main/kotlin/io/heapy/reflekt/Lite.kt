@file:Suppress("NO_REFLECTION_IN_CLASS_PATH", "UNCHECKED_CAST")

package io.heapy.reflekt

import io.heapy.reflekt.lite.*
import java.util.concurrent.ConcurrentHashMap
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

private val classes = ConcurrentHashMap<Class<*>, IndexedClass<*>>()

fun <T : Any> liteClass(type: Class<T>): LiteClass<T> {
    classes[type]?.let { return it as LiteClass<T> }
    val source = type.kotlin
    val entry = indexedEntry(source) ?: return type.originalClass
    val result = IndexedClass(source, entry)
    return classes.putIfAbsent(type, result) as? LiteClass<T> ?: result
}

fun <T : Any> litePackage(type: Class<T>): LitePackage<T> {
    val functions = catalog.facades[Reflection.getOrCreateKotlinPackage(type)] ?: return type.originalPackage
    return object : LitePackage<T> {
        override val members get() = functions.map { FunctionAdapter(it, type) }
    }
}

fun <T : Any> litePrimary(type: LiteClass<T>): LiteFunction<T>? =
    if (type is IndexedClass<T>) type.primary else type.originalPrimary

fun liteCompanion(type: kotlinx.reflect.lite.KDeclarationContainer): LiteClass<*>? =
    if (type is IndexedClass<*>) type.nestedClasses.firstOrNull { it.isCompanion } else type.originalCompanion

fun liteSingleMember(type: LiteClass<*>, name: String): LiteCallable<*> {
    if (type is IndexedClass<*>) type.byName[name]?.let { return it }
    return type.members.single { it.name == name }
}

suspend fun <R> liteCallSuspend(value: LiteCallable<R>, vararg args: Any?): R =
    if (value is CallableAdapter<R>) indexedCallSuspend(value.original, *args) else value.originalSuspend(*args)

fun liteAccessible(value: LiteCallable<*>): Boolean =
    if (value is CallableAdapter<*>) value.accessible else value.originalAccessible

fun setLiteAccessible(value: LiteCallable<*>, enabled: Boolean) {
    if (value is CallableAdapter<*>) value.accessible = enabled else value.originalAccessible = enabled
}
