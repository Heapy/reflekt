package io.heapy.reflekt.access

import kotlin.reflect.*

/** Share KFunction forwarding and accessor metadata across all property shapes. */
internal abstract class Accessor<R, V, P : KProperty<V>>(
    override val property: P, private val function: KFunction<R>,
) : KFunction<R> by function, KProperty.Accessor<V> {
    override val name get() = if (this is KProperty.Getter<*>) "<get-${property.name}>" else "<set-${property.name}>"
    override val annotations: List<Annotation>
        get() {
            val target = declarationOf(function) ?: return function.annotations
            if (target.flags.isSetter) return target.annotations
            return target.getterAnnotations ?: (target.reference as KProperty<*>).getter.annotations
        }
}
