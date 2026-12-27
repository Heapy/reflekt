package io.heapy.reflekt.resolution

import io.heapy.reflekt.access.declarationOf
import io.heapy.reflekt.access.hasAccessGrant
import io.heapy.reflekt.access.readDelegate
import io.heapy.reflekt.access.readMember
import io.heapy.reflekt.access.unitResult
import io.heapy.reflekt.access.writeMember
import kotlin.jvm.internal.CallableReference
import kotlin.reflect.*

// The base interface erases arity. Context properties expose their own accessor directly.
public fun indexedGetter(property: KProperty<*>): KProperty.Getter<*> = when (property) {
    is KProperty0<*> -> indexedGetter0(property)
    is KProperty1<*, *> -> indexedGetter1(property)
    is KProperty2<*, *, *> -> indexedGetter2(property)
    else -> property.getter
}

public fun indexedSetter(property: KMutableProperty<*>): KMutableProperty.Setter<*> = when (property) {
    is KMutableProperty0<*> -> indexedSetter0(property)
    is KMutableProperty1<*, *> -> indexedSetter1(property)
    is KMutableProperty2<*, *, *> -> indexedSetter2(property)
    else -> property.setter
}

@Suppress("UNCHECKED_CAST")
public fun <V> indexedGetter0(property: KProperty0<V>): KProperty0.Getter<V> {
    val function = property.lookup() as? KFunction<V> ?: return property.getter
    return Getter0(property, function)
}

@Suppress("UNCHECKED_CAST")
public fun <T, V> indexedGetter1(property: KProperty1<T, V>): KProperty1.Getter<T, V> {
    val function = property.lookup() as? KFunction<V> ?: return property.getter
    return readMember(property, function)
}

@Suppress("UNCHECKED_CAST")
public fun <T, E, V> indexedGetter2(property: KProperty2<T, E, V>): KProperty2.Getter<T, E, V> {
    val function = property.lookup() as? KFunction<V> ?: return property.getter
    return Getter2(property, function)
}

public fun <T, V> indexedDelegate(property: KProperty1<T, V>, receiver: T): Any? {
    if (property !is CallableReference || hasAccessGrant(property)) return property.getDelegate(receiver)
    val target = declarationOf(property.lookup()) ?: return property.getDelegate(receiver)
    if (target.delegate == null) return null
    return target.readDelegate(receiver, publicGrant(property, target.flags.bits))
}

public fun indexedIsLateinit(property: KProperty<*>): Boolean =
    declarationOf(property.lookup())?.flags?.isLateinit ?: property.isLateinit

public fun indexedIsConst(property: KProperty<*>): Boolean =
    declarationOf(property.lookup())?.flags?.isConst ?: property.isConst

public fun <V> indexedSetter0(property: KMutableProperty0<V>): KMutableProperty0.Setter<V> {
    val function = property.lookup(setter = true) ?: return property.setter
    return Setter0(property, function.unitResult())
}

public fun <T, V> indexedSetter1(property: KMutableProperty1<T, V>): KMutableProperty1.Setter<T, V> {
    val function = property.lookup(setter = true) ?: return property.setter
    return writeMember(property, function.unitResult())
}

public fun <T, E, V> indexedSetter2(property: KMutableProperty2<T, E, V>): KMutableProperty2.Setter<T, E, V> {
    val function = property.lookup(setter = true) ?: return property.setter
    return Setter2(property, function.unitResult())
}
