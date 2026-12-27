package io.heapy.reflekt.access

import kotlin.reflect.*

/** Share KFunction forwarding across the six getter and setter shapes. */
internal abstract class Accessor<R>(private val function: KFunction<R>) : KFunction<R> by function {
    override val annotations: List<Annotation>
        get() {
            val target = declarationOf(function) ?: return function.annotations
            if (target.flags.isSetter) return target.annotations
            return target.getterAnnotations ?: (target.reference as KProperty<*>).getter.annotations
        }
}

internal class PropertyGetter<T, V>(
    override val property: KProperty1<T, V>, function: KFunction<V>,
) : KProperty1.Getter<T, V>, Accessor<V>(function) {
    override val name get() = "<get-${property.name}>"
    override fun invoke(receiver: T) = property.get(receiver)
}

// Both the indexed setter slot and the checked writer have the JVM return type Unit.
@Suppress("UNCHECKED_CAST")
internal class PropertySetter<T, V>(
    override val property: KMutableProperty1<T, V>, function: KFunction<*>,
) : KMutableProperty1.Setter<T, V>, Accessor<Unit>(function as KFunction<Unit>) {
    override val name get() = "<set-${property.name}>"
    override fun invoke(receiver: T, value: V) = property.set(receiver, value)
}
