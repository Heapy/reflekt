package io.heapy.reflekt.resolution

import io.heapy.reflekt.access.declarationOf
import io.heapy.reflekt.access.hasAccessGrant
import io.heapy.reflekt.access.readDelegate
import io.heapy.reflekt.access.readMember
import io.heapy.reflekt.access.writeMember
import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.index.prepareDeclaration
import io.heapy.reflekt.model.CLASS_ANNOTATION_LOOKUP
import io.heapy.reflekt.model.CLASS_INTERFACE_ANNOTATIONS
import io.heapy.reflekt.model.CLASS_JVM_MEMBER_DISPATCH
import io.heapy.reflekt.model.CLASS_SIGNATURE_ANNOTATIONS
import kotlin.jvm.internal.CallableReference
import kotlin.reflect.*

// Descriptor accessors expose their name and property without resolving the
// declaration. Binding a receiver already reads its class, but no interfaces.
internal fun TypeEntry.deferAccessor(bound: Boolean): Boolean {
    if (!flags.has(CLASS_ANNOTATION_LOOKUP or CLASS_INTERFACE_ANNOTATIONS or CLASS_SIGNATURE_ANNOTATIONS)) return false
    if (!bound) return !flags.has(CLASS_JVM_MEMBER_DISPATCH)
    prepareDeclaration()
    return true
}

// Keep each public arity intact across the erased JVM accessor boundary.
public fun indexedGetter(property: KProperty<*>): KProperty.Getter<*> {
    if (property is KProperty0<*> || property is KProperty1<*, *> || property is KProperty2<*, *, *>) {
        val function = property.lookup(accessor = true)
        if (function is KProperty.Getter<*>) return function
        if (function != null) return readMember(property, function)
    }
    return property.getter
}

public fun indexedSetter(property: KMutableProperty<*>): KMutableProperty.Setter<*> {
    if (property is KMutableProperty0<*> || property is KMutableProperty1<*, *> || property is KMutableProperty2<*, *, *>) {
        val function = property.lookup(setter = true, accessor = true)
        if (function is KMutableProperty.Setter<*>) return function
        if (function != null) return writeMember(property, function)
    }
    return property.setter
}

@Suppress("UNCHECKED_CAST")
private fun <T : KProperty.Accessor<*>> KProperty.Accessor<*>.typed(): T = this as T

public fun <V> indexedGetter0(property: KProperty0<V>): KProperty0.Getter<V> =
    indexedGetter(property).typed()

public fun <T, V> indexedGetter1(property: KProperty1<T, V>): KProperty1.Getter<T, V> =
    indexedGetter(property).typed()

public fun <T, E, V> indexedGetter2(property: KProperty2<T, E, V>): KProperty2.Getter<T, E, V> =
    indexedGetter(property).typed()

public fun <T, V> indexedDelegate(property: KProperty1<T, V>, receiver: T): Any? {
    if (property !is CallableReference || hasAccessGrant(property)) return property.getDelegate(receiver)
    val target = declarationOf(property.lookup()) ?: return property.getDelegate(receiver)
    if (target.delegate == null) return null
    return target.readDelegate(receiver, AccessKey.resolve(property, target.bits))
}

public fun indexedIsLateinit(property: KProperty<*>): Boolean =
    declarationOf(property.lookup())?.isLateinit ?: property.isLateinit

public fun indexedIsConst(property: KProperty<*>): Boolean =
    declarationOf(property.lookup())?.isConst ?: property.isConst

public fun <V> indexedSetter0(property: KMutableProperty0<V>): KMutableProperty0.Setter<V> =
    indexedSetter(property).typed()

public fun <T, V> indexedSetter1(property: KMutableProperty1<T, V>): KMutableProperty1.Setter<T, V> =
    indexedSetter(property).typed()

public fun <T, E, V> indexedSetter2(property: KMutableProperty2<T, E, V>): KMutableProperty2.Setter<T, E, V> =
    indexedSetter(property).typed()
