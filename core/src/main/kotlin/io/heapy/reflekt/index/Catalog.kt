package io.heapy.reflekt.index

import io.heapy.reflekt.metadata.ClassMetadata
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.metadata.immutableCopy
import io.heapy.reflekt.metadata.qualifiedIndexName
import io.heapy.reflekt.metadata.qualifiedNames
import io.heapy.reflekt.metadata.snapshot
import io.heapy.reflekt.model.ClassModifiers
import java.util.Collections
import kotlin.reflect.*

/** Registration closes before the maps become visible, even if a provider retains its sink. */
public class Catalog internal constructor(register: CatalogBuilder.() -> Unit) {
    public val types: Map<KClass<*>, TypeEntry>
    @JvmSynthetic @JvmField internal val names: Map<String, KClass<*>>
    public val functions: List<FunctionEntry>
    @JvmSynthetic @JvmField internal val facades: Map<KDeclarationContainer, List<KFunction<*>>>
    public val declarations: List<KFunction<*>>
    @JvmSynthetic @JvmField internal val topLevel: Map<KDeclarationContainer, Map<String, Lazy<ClassMetadata>>>

    init {
        val source = Entries()
        val sink = CatalogBuilder(source)
        try {
            sink.register()
        } finally {
            // The catalog owns the entries. A provider may keep its sink, even after failure.
            sink.close(false)
        }
        types = Collections.unmodifiableMap(source.types)
        names = Collections.unmodifiableMap(source.names)
        functions = Collections.unmodifiableList(source.functions)
        facades = source.facades.immutableGroups()
        declarations = Collections.unmodifiableList(source.declarations)
        topLevel = source.topLevel.snapshot { it.snapshot() }
    }

    private fun <K, T> Map<K, List<T>>.immutableGroups(): Map<K, List<T>> = snapshot { it.immutableCopy() }
}

internal class Entries {
    @JvmField val types = linkedMapOf<KClass<*>, TypeEntry>()
    @JvmField val names = mutableMapOf<String, KClass<*>>()
    @JvmField val functions = mutableListOf<FunctionEntry>()
    @JvmField val facades = mutableMapOf<KDeclarationContainer, MutableList<KFunction<*>>>()
    @JvmField val declarations = mutableListOf<KFunction<*>>()
    @JvmField val topLevel = mutableMapOf<KDeclarationContainer, MutableMap<String, Lazy<ClassMetadata>>>()

    // A KClass can reenter registration from hashCode, equals or qualifiedName.
    // Finish both writes before a nested insertion can resize a map in use.
    // The shared empty list marks a write without allocating a queue on the normal path.
    private var pending: List<TypeEntry>? = null

    fun add(entry: TypeEntry) {
        val later = pending
        if (later != null) {
            if (later is ArrayList) later.add(entry) else pending = arrayListOf(entry)
            return
        }
        pending = emptyList()
        try {
            var next: TypeEntry? = entry
            var position = 0
            while (next != null) {
                val type = next.type
                val name = type.qualifiedIndexName()
                types[type] = next
                if (name != null) names[name] = type
                next = pending?.getOrNull(position++)
            }
        } finally {
            pending = null
        }
    }
}

internal class CatalogBuilder(private var many: Entries?) : IndexSink {
    constructor() : this(null)

    // A one-type file needs no tables. The aggregate supplies its own upfront.
    private var single: TypeEntry? = null
    private var done = false

    @Synchronized fun close(keepFile: Boolean): CatalogBuilder {
        done = true
        if (!keepFile) {
            single = null
            many = null
        }
        return this
    }

    private fun entries(): Entries {
        val existing = many
        if (existing != null) return existing
        // Publish the table before a KClass callback can register another declaration.
        val first = single
        single = null
        val data = Entries()
        many = data
        if (first != null) data.add(first)
        return data
    }

    fun find(type: KClass<*>): TypeEntry? {
        val first = single
        if (first != null && first.type == type) return first
        return many?.types?.get(type)
    }

    fun find(name: String): TypeEntry? {
        val data = many
        if (data == null) {
            val first = single ?: return null
            return if (first.type.qualifiedIndexName() == name) first else null
        }
        val type = data.names[name] ?: return null
        return data.types[type]
    }

    @Synchronized
    override fun addType(
        type: KClass<*>, annotations: String, ancestors: String, instance: (() -> Any)?,
        modifiers: Int, constructors: ((MetadataBuilder) -> Unit)?, details: (MetadataBuilder) -> Unit,
    ) {
        if (done) return
        val entry = TypeEntry(type, annotations.qualifiedNames(), ancestors.qualifiedNames(),
            instance, ClassModifiers(modifiers), constructors, details)
        if (single == null && many == null) single = entry else entries().add(entry)
    }

    @Synchronized fun include(file: CatalogBuilder) {
        if (done) return
        val aggregate = entries()
        val first = file.single
        if (first != null) aggregate.add(first)
        val data = file.many ?: return
        // Overwriting an existing type does not move it to the end of the insertion order.
        aggregate.types.putAll(data.types)
        aggregate.names.putAll(data.names)
        aggregate.functions += data.functions
        aggregate.declarations += data.declarations
        for ((key, members) in data.facades) {
            val group = aggregate.facades[key]
            if (group == null) aggregate.facades[key] = ArrayList(members) else group.addAll(members)
        }
        for ((key, members) in data.topLevel) {
            val declarations = aggregate.topLevel[key]
            if (declarations == null) aggregate.topLevel[key] = LinkedHashMap(members) else declarations.putAll(members)
        }
    }

    @Synchronized
    override fun addFunction(function: KFunction<*>, annotations: String, signature: KType, details: (MetadataBuilder) -> Unit, typed: Boolean, completeFacade: Boolean) {
        if (done) return
        val data = entries()
        registerTopLevel(function, details)
        if (completeFacade && function is kotlin.jvm.internal.CallableReference) {
            val owner = function.owner
            var group = data.facades[owner]
            if (group == null) {
                group = ArrayList()
                data.facades[owner] = group
            }
            group.add(function)
        }
        data.declarations += function
        if (typed) data.functions += FunctionEntry(function, annotations.qualifiedNames(), signature)
    }

    @Synchronized
    override fun addProperty(property: KProperty<*>, details: (MetadataBuilder) -> Unit) {
        if (!done) registerTopLevel(property, details)
    }

    private fun registerTopLevel(reference: KCallable<*>, details: (MetadataBuilder) -> Unit) {
        if (reference is kotlin.jvm.internal.CallableReference) {
            val files = entries().topLevel
            val owner = reference.owner
            var declarations = files[owner]
            if (declarations == null) {
                declarations = LinkedHashMap()
                files[owner] = declarations
            }
            // The initializer can lose to a concurrent or recursive lookup. Only its winner may link handles.
            declarations[reference.signature] = lazy(LazyThreadSafetyMode.PUBLICATION) { buildMetadata(details) }
        }
    }
}
