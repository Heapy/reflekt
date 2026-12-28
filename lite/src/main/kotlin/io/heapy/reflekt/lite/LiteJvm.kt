@file:Suppress("NO_REFLECTION_IN_CLASS_PATH", "UNCHECKED_CAST")

package io.heapy.reflekt.lite

import io.heapy.reflekt.access.declarationOwner
import io.heapy.reflekt.index.indexedEntry
import io.heapy.reflekt.index.indexedFacade
import java.lang.invoke.MethodType
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import kotlin.jvm.internal.CallableReference
import kotlin.reflect.*
import kotlinx.reflect.lite.KCallable as LiteCallable
import kotlinx.reflect.lite.KClass as LiteClass
import kotlinx.reflect.lite.KFunction as LiteFunction
import kotlinx.reflect.lite.KProperty1 as LiteMemberProperty
import kotlinx.reflect.lite.KType as LiteType
import kotlinx.reflect.lite.jvm.java as originalJava
import kotlinx.reflect.lite.jvm.javaConstructor as originalConstructor
import kotlinx.reflect.lite.jvm.javaField as originalField
import kotlinx.reflect.lite.jvm.javaGetter as originalGetter
import kotlinx.reflect.lite.jvm.javaMethod as originalMethod
import kotlinx.reflect.lite.jvm.javaSetter as originalSetter
import kotlinx.reflect.lite.jvm.javaType as originalType
import kotlinx.reflect.lite.jvm.kotlin as originalClass
import kotlinx.reflect.lite.jvm.kotlinFunction as originalFunction
import kotlinx.reflect.lite.jvm.kotlinPackage as originalPackage
import kotlinx.reflect.lite.jvm.kotlinProperty as originalProperty

public fun litePropertyFromField(field: java.lang.reflect.Field): kotlinx.reflect.lite.KProperty<*>? {
    if (field.isSynthetic) return null
    if (indexedEntry(field.declaringClass.kotlin) == null) return field.originalProperty
    val owner = liteClass(field.declaringClass)
    val container = if (Modifier.isStatic(field.modifiers)) liteCompanion(owner) ?: owner else owner
    val properties = container.members.filterIsInstance<kotlinx.reflect.lite.KProperty<*>>()
    val unique = properties.singleOrNull { it.name == field.name }
    if (unique is LiteMemberProperty<*, *>) return unique
    // An extension can precede the backing property in declaration order.
    return properties.singleOrNull { it is LiteMemberProperty<*, *> && it.name == field.name && liteJavaField(it) == field }
        ?: field.originalProperty?.takeIf { it.originalField == field }
}

private fun descriptor(result: Class<*>, arguments: Array<Class<*>>) =
    MethodType.methodType(result, arguments.toList()).toMethodDescriptorString()

private fun Method.signature() = name + descriptor(returnType, parameterTypes)

private val LiteFunction<*>.indexedSignature: String?
    get() = ((this as? FunctionAdapter<*>)?.original as? CallableReference)?.signature

public fun liteFunctionFromMethod(method: Method): LiteFunction<*>? {
    // A real @JvmSynthetic declaration has metadata. An erased bridge does not.
    if (method.isBridge) return null
    val owner = method.declaringClass
    val signature = method.signature()
    val members = when {
        !Modifier.isStatic(method.modifiers) -> liteClass(owner).members
        indexedFacade(owner) != null -> litePackage(owner).members
        // @JvmStatic points at a companion method with the same descriptor but another owner.
        else -> return method.originalFunction?.takeIf { it.originalMethod?.signature() == signature }
    }
    for (member in members) {
        if (member !is LiteFunction<*>) continue
        val candidate = member.indexedSignature
        if (candidate == signature || (candidate == null && liteJavaMethod(member) == method)) return member
    }
    return null
}

public fun <T : Any> liteFunctionFromConstructor(ctor: java.lang.reflect.Constructor<T>): LiteFunction<T>? {
    if (indexedEntry(ctor.declaringClass.kotlin) == null) return ctor.originalFunction
    val signature = "<init>" + descriptor(Void.TYPE, ctor.parameterTypes)
    return liteClass(ctor.declaringClass).constructors.firstOrNull { it.indexedSignature == signature }
        ?: ctor.originalFunction
}

public fun <T> liteJava(type: LiteClass<T>): Class<T> =
    if (type is IndexedClass<*>) type.source.java as Class<T> else type.originalJava

// Lite's JVM extensions cast to its private implementations. Resolve their native counterpart only on demand.
private fun LiteCallable<*>.nativeCallable(): LiteCallable<*>? {
    if (this !is CallableAdapter<*>) return this
    val facade = (this as? FunctionAdapter<*>)?.facade
    val type = declarationOwner(original)?.java?.originalClass
    val container = type ?: facade?.originalPackage ?: return null
    val candidates = if (name == "<init>") type?.constructors ?: return null else container.members.filter {
        it.name == name && (it is LiteFunction<*>) == (this is LiteFunction<*>)
    }
    if (candidates.size <= 1) return candidates.singleOrNull()
    if (this is LiteFunction<*> && name != "<init>") indexedSignature?.let { signature ->
        return candidates.singleOrNull { (it as? LiteFunction<*>)?.originalMethod?.signature() == signature }
    }
    val signature = parameters.map { (it.type.classifier as? LiteClass<*>)?.qualifiedName }
    return candidates.singleOrNull { candidate ->
        candidate.parameters.map { (it.type.classifier as? LiteClass<*>)?.qualifiedName } == signature
    }
}

public fun <T> liteJavaConstructor(value: LiteFunction<T>): java.lang.reflect.Constructor<T>? =
    (value.nativeCallable() as? LiteFunction<T>)?.originalConstructor

public fun liteJavaMethod(value: LiteFunction<*>): java.lang.reflect.Method? = when (value) {
    is kotlinx.reflect.lite.KProperty.Getter<*> -> liteJavaGetter(value.property)
    is kotlinx.reflect.lite.KMutableProperty.Setter<*> -> liteJavaSetter(value.property as kotlinx.reflect.lite.KMutableProperty<*>)
    else -> (value.nativeCallable() as? LiteFunction<*>)?.originalMethod
}

public fun liteJavaField(value: kotlinx.reflect.lite.KProperty<*>): java.lang.reflect.Field? {
    (value.nativeCallable() as? kotlinx.reflect.lite.KProperty<*>)?.originalField?.let { return it }
    // A companion property can store its backing field on the enclosing class.
    val owner = (value as? PropertyAdapter)?.original?.let(::declarationOwner)?.java ?: return null
    val host = owner.declaringClass ?: return null
    if (!liteClass(owner).isCompanion) return null
    return try {
        host.getDeclaredField(value.name).takeIf { Modifier.isStatic(it.modifiers) && !it.isSynthetic }
    } catch (_: NoSuchFieldException) {
        null
    }
}

public fun liteJavaGetter(value: kotlinx.reflect.lite.KProperty<*>): java.lang.reflect.Method? =
    (value.nativeCallable() as? kotlinx.reflect.lite.KProperty<*>)?.originalGetter

public fun liteJavaSetter(value: kotlinx.reflect.lite.KMutableProperty<*>): java.lang.reflect.Method? =
    (value.nativeCallable() as? kotlinx.reflect.lite.KMutableProperty<*>)?.originalSetter

@OptIn(ExperimentalStdlibApi::class)
public fun liteJavaType(value: LiteType): java.lang.reflect.Type =
    if (value is TypeAdapter) value.source.javaType else value.originalType
