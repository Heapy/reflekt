package io.heapy.reflekt.access

import io.heapy.reflekt.invocation.IndexedInvoker
import io.heapy.reflekt.invocation.ViewParameter
import kotlin.reflect.*

/** Share KFunction forwarding and accessor metadata across all property shapes. */
internal abstract class Accessor<R, V, P : KProperty<V>>(
    override val property: P, private val function: KFunction<R>,
) : KFunction<R> by function, KProperty.Accessor<V> {
    override val name get() = if (this is KProperty.Getter<*>) "<get-${property.name}>" else "<set-${property.name}>"
    // Aliases of an accessor denote the same declaration. Grants stay with the property handle.
    override fun equals(other: Any?) = this === other || (other is Accessor<*, *, *> &&
        (this is KProperty.Getter<*>) == (other is KProperty.Getter<*>) && property == other.property)
    override fun hashCode() = property.hashCode()

    @Volatile private var keys: List<KParameter>? = null
    override val parameters: List<KParameter>
        get() {
            if (this !is KProperty.Getter<*>) return function.parameters
            val existing = keys
            if (existing != null) return existing
            val aliases = buildList {
                for (parameter in function.parameters) add(ViewParameter(parameter))
            }
            return publish(aliases)
        }

    // Keep callbacks outside the monitor. Every racing reader must use the same callBy keys.
    @Synchronized private fun publish(aliases: List<KParameter>): List<KParameter> =
        keys ?: aliases.also { keys = it }

    // Only parameter identity changes. The typed accessor returns the same indexed function's result.
    @Suppress("UNCHECKED_CAST")
    override fun callBy(args: Map<KParameter, Any?>): R =
        (function as IndexedInvoker).dispatchBy(args, parameters, null, useOverrideDefaults = true) as R

    override val annotations: List<Annotation>
        get() {
            val target = declarationOf(function) ?: return function.annotations
            if (target.isSetter) return target.annotations
            return target.getterAnnotations ?: (target.reference as KProperty<*>).getter.annotations
        }
}
