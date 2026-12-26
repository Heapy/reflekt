@file:Suppress("NO_REFLECTION_IN_CLASS_PATH", "UNCHECKED_CAST")

package io.heapy.reflekt

import io.heapy.reflekt.access.declarationOwner
import io.heapy.reflekt.lite.*
import kotlin.jvm.internal.CallableReference
import kotlin.reflect.*
import kotlinx.reflect.lite.KCallable as LiteCallable
import kotlinx.reflect.lite.KClass as LiteClass
import kotlinx.reflect.lite.KFunction as LiteFunction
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
    return liteClass(field.declaringClass).members.filterIsInstance<kotlinx.reflect.lite.KProperty<*>>()
        .firstOrNull { it.name == field.name } ?: field.originalProperty
}

public fun liteFunctionFromMethod(method: java.lang.reflect.Method): LiteFunction<*>? {
    val owner = method.declaringClass
    if (java.lang.reflect.Modifier.isStatic(method.modifiers)) {
        if (indexedFacade(owner) == null) return method.originalFunction
        return litePackage(owner).members.filterIsInstance<LiteFunction<*>>().singleOrNull { it.name == method.name }
            ?: method.originalFunction
    }
    if (indexedEntry(owner.kotlin) == null) return method.originalFunction
    return liteClass(owner).members.filterIsInstance<LiteFunction<*>>().singleOrNull { it.name == method.name }
        ?: method.originalFunction
}

public fun <T : Any> liteFunctionFromConstructor(ctor: java.lang.reflect.Constructor<T>): LiteFunction<T>? {
    if (indexedEntry(ctor.declaringClass.kotlin) == null) return ctor.originalFunction
    val signature = "<init>" + java.lang.invoke.MethodType.methodType(Void.TYPE, ctor.parameterTypes.toList())
        .toMethodDescriptorString()
    return liteClass(ctor.declaringClass).constructors.firstOrNull {
        ((it as? FunctionAdapter<*>)?.original as? CallableReference)?.signature == signature
    } ?: ctor.originalFunction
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

public fun liteJavaField(value: kotlinx.reflect.lite.KProperty<*>): java.lang.reflect.Field? =
    (value.nativeCallable() as? kotlinx.reflect.lite.KProperty<*>)?.originalField

public fun liteJavaGetter(value: kotlinx.reflect.lite.KProperty<*>): java.lang.reflect.Method? =
    (value.nativeCallable() as? kotlinx.reflect.lite.KProperty<*>)?.originalGetter

public fun liteJavaSetter(value: kotlinx.reflect.lite.KMutableProperty<*>): java.lang.reflect.Method? =
    (value.nativeCallable() as? kotlinx.reflect.lite.KMutableProperty<*>)?.originalSetter

@OptIn(ExperimentalStdlibApi::class)
public fun liteJavaType(value: LiteType): java.lang.reflect.Type =
    if (value is TypeAdapter) value.source.javaType else value.originalType
