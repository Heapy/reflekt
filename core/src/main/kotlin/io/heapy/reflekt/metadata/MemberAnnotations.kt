package io.heapy.reflekt.metadata

import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.model.FUNCTION_SETTER
import java.lang.reflect.Modifier
import java.util.IdentityHashMap
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.ClassBasedDeclarationContainer
import kotlin.reflect.KParameter
import kotlin.reflect.KProperty

// Descriptor-based Full reads the annotations on all methods of one JVM class,
// then its constructors and fields. A direct constructor read remains independent.
internal class MemberAnnotations {
    private val methods = mutableListOf<DeferredAnnotations>()
    private val trailing = mutableListOf<DeferredAnnotations>()
    private val signatures = IdentityHashMap<DeferredAnnotations, String>()
    private var owner: Class<*>? = null
    @Volatile private var closed = false
    private val scans by lazy(LazyThreadSafetyMode.PUBLICATION) { partition() }

    fun close() { closed = true }

    private fun load(row: DeferredAnnotations) {
        // Providers may inspect an early row before supplying the remaining declarations.
        val groups = if (closed) scans else partition()
        groups.getValue(row).failure?.let { throw it }
    }

    fun register(function: GeneratedFunction, parameters: List<ParameterMetadata>) {
        if (function.isConstructor) return
        val ref = function.reference as? CallableReference ?: return
        val signature = if (function.isSetter) JvmMemberSignatures.setter(ref.signature) ?: return else ref.signature
        fun bind(rows: List<Annotation>?, property: Boolean = false) {
            if (rows !is DeferredAnnotations) return
            if (owner == null) owner = (ref.owner as? ClassBasedDeclarationContainer)?.jClass
            signatures[rows] = if (property) JvmMemberSignatures.property(signature) else signature
        }
        bind(function.metadata, ref is KProperty<*> && !function.isSetter)
        if (!function.isSetter) bind(function.getterAnnotations)
        // The JVM parameter view wraps these rows to read a complete table.
        // The descriptor scan needs the original declaration identities.
        for (slot in parameters) bind(slot.metadata)
    }

    // Never hash a row before publication. JVM static bridges have no Kotlin
    // declaration on the enclosing type, so read their tables in method order.
    private fun partition(): Map<DeferredAnnotations, Scan> {
        val result = IdentityHashMap<DeferredAnnotations, Scan>()
        fun schedule(rows: List<DeferredAnnotations>, trailing: List<DeferredAnnotations>) {
            val scan = if (closed) Scan(rows, trailing) else Scan(rows.toList(), trailing.toList())
            for (row in rows) result[row] = scan
        }
        val type = owner
        val groups = mutableMapOf<String?, MutableList<DeferredAnnotations>>()
        for (row in methods) groups.getOrPut(signatures[row]) { mutableListOf() }.add(row)
        if (type == null) {
            schedule(methods, trailing)
            return result
        }
        val main = ordered(type, groups)
        // Compatibility mode moves the property markers to a separate JVM class.
        if (type.isInterface && groups.isNotEmpty()) {
            val carrier = try {
                Class.forName(type.name + "\$DefaultImpls", false, type.classLoader)
            } catch (_: ClassNotFoundException) {
                null
            }
            if (carrier != null) schedule(ordered(carrier, groups), emptyList())
        }
        for (other in groups.values) main.addAll(other)
        schedule(main, trailing)
        return result
    }

    private fun ordered(
        carrier: Class<*>, groups: MutableMap<String?, MutableList<DeferredAnnotations>>,
    ): MutableList<DeferredAnnotations> {
        val rows = mutableListOf<DeferredAnnotations>()
        val declared = try {
            carrier.declaredMethods
        } catch (_: NoClassDefFoundError) {
            // An unindexed signature may refer to a missing optional dependency.
            return rows
        }
        for (method in declared) {
            val registered = groups.remove(JvmMemberSignatures.of(method))
            if (registered != null) rows.addAll(registered)
            else if (carrier == owner && Modifier.isStatic(method.modifiers) && !method.isSynthetic) {
                rows += DeferredAnnotations(null) {
                    method.declaredAnnotations
                    method.parameterAnnotations
                    emptyList()
                }
            }
        }
        return rows
    }

    // The generator appends fields after constructors. They cause initialization
    // during descriptor scans but never contribute to a property's annotations.
    fun field(read: () -> List<Annotation>) {
        trailing.add(DeferredAnnotations(null, load = read))
    }

    fun add(grouped: Boolean, constructor: Boolean, read: () -> List<Annotation>): List<Annotation> = when {
        constructor -> DeferredAnnotations(null, load = read).also(trailing::add)
        grouped -> DeferredAnnotations(::load, load = read).also(methods::add)
        else -> DeferredAnnotations(null, ::load, read).also(methods::add)
    }

    private class Scan(methods: List<DeferredAnnotations>, trailing: List<DeferredAnnotations>) {
        val failure by lazy(LazyThreadSafetyMode.PUBLICATION) {
            try {
                for (method in methods) method.values
                for (row in trailing) row.values
                null
            } catch (error: ExceptionInInitializerError) {
                error
            }
        }
    }

    companion object {
        // Executable.getParameterAnnotations reads all JVM parameters in one call.
        // The descriptor-based class scan already includes its method parameters.
        fun snapshotParameters(
            inputs: List<ParameterMetadata>, flags: Int, readers: List<DeferredAnnotations>?,
            method: DeferredAnnotations?, headers: CallerHeaders?,
        ): List<KParameter> {
            if (headers == null && readers == null && method == null) return inputs.immutableCopy()
            val physical = inputs.size - if (inputs.firstOrNull()?.kind == KParameter.Kind.INSTANCE) 1 else 0
            if (physical == 0 || physical == 1 && headers == null && method == null) return inputs.immutableCopy()
            val batch: (DeferredAnnotations) -> Unit = {
                // Static method selection precedes the adapter and the JVM parameter table.
                method?.read()
                headers?.read()
                if (readers != null) for (reader in readers) reader.values
            }
            return buildList(inputs.size) {
                for (input in inputs) {
                    // A synthetic setter value has no parameter in Kotlin metadata.
                    val synthetic = flags and FUNCTION_SETTER != 0 &&
                        input.kind == KParameter.Kind.VALUE && input.name == null
                    add(if (synthetic) input else input.withAnnotationBatch(batch))
                }
            }
        }
    }
}
