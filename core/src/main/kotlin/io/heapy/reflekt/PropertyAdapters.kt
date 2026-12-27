package io.heapy.reflekt

import io.heapy.reflekt.access.declarationOf
import io.heapy.reflekt.resolution.lookup
import kotlin.reflect.*

/** Share KFunction forwarding across the six getter and setter shapes. */
private abstract class Accessor<R>(private val function: KFunction<R>) : KFunction<R> by function {
    override val annotations: List<Annotation>
        get() {
            val target = declarationOf(function) ?: return function.annotations
            if (target.flags.isSetter) return target.annotations
            return target.getterAnnotations ?: (target.reference as KProperty<*>).getter.annotations
        }
}

@Suppress("UNCHECKED_CAST")
public fun <V> indexedGetter0(property: KProperty0<V>): KProperty0.Getter<V> {
    val function = property.lookup() as? KFunction<V> ?: return property.getter
    return object : KProperty0.Getter<V>, Accessor<V>(function) {
        override val property get() = property
        override val name get() = "<get-${property.name}>"
        override fun invoke() = property.get()
    }
}

@Suppress("UNCHECKED_CAST")
public fun <T, V> indexedGetter1(property: KProperty1<T, V>): KProperty1.Getter<T, V> {
    val function = property.lookup() as? KFunction<V> ?: return property.getter
    return object : KProperty1.Getter<T, V>, Accessor<V>(function) {
        override val property get() = property
        override val name get() = "<get-${property.name}>"
        override fun invoke(receiver: T) = property.get(receiver)
    }
}

@Suppress("UNCHECKED_CAST")
public fun <T, E, V> indexedGetter2(property: KProperty2<T, E, V>): KProperty2.Getter<T, E, V> {
    val function = property.lookup() as? KFunction<V> ?: return property.getter
    return object : KProperty2.Getter<T, E, V>, Accessor<V>(function) {
        override val property get() = property
        override val name get() = "<get-${property.name}>"
        override fun invoke(receiver: T, extension: E) = property.get(receiver, extension)
    }
}

public fun indexedIsLateinit(property: KProperty<*>): Boolean =
    property.lookup()?.let(::declarationOf)?.flags?.isLateinit ?: property.isLateinit

public fun indexedIsConst(property: KProperty<*>): Boolean =
    property.lookup()?.let(::declarationOf)?.flags?.isConst ?: property.isConst

@Suppress("UNCHECKED_CAST")
public fun <V> indexedSetter0(property: KMutableProperty0<V>): KMutableProperty0.Setter<V> {
    val function = property.lookup(setter = true) as? KFunction<Unit> ?: return property.setter
    return object : KMutableProperty0.Setter<V>, Accessor<Unit>(function) {
        override val property get() = property
        override val name get() = "<set-${property.name}>"
        override fun invoke(value: V) = property.set(value)
    }
}

@Suppress("UNCHECKED_CAST")
public fun <T, V> indexedSetter1(property: KMutableProperty1<T, V>): KMutableProperty1.Setter<T, V> {
    val function = property.lookup(setter = true) as? KFunction<Unit> ?: return property.setter
    return object : KMutableProperty1.Setter<T, V>, Accessor<Unit>(function) {
        override val property get() = property
        override val name get() = "<set-${property.name}>"
        override fun invoke(receiver: T, value: V) = property.set(receiver, value)
    }
}

@Suppress("UNCHECKED_CAST")
public fun <T, E, V> indexedSetter2(property: KMutableProperty2<T, E, V>): KMutableProperty2.Setter<T, E, V> {
    val function = property.lookup(setter = true) as? KFunction<Unit> ?: return property.setter
    return object : KMutableProperty2.Setter<T, E, V>, Accessor<Unit>(function) {
        override val property get() = property
        override val name get() = "<set-${property.name}>"
        override fun invoke(receiver: T, extension: E, value: V) = property.set(receiver, extension, value)
    }
}
