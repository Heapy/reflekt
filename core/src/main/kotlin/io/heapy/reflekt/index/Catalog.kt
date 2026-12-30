package io.heapy.reflekt.index

import io.heapy.reflekt.metadata.ClassMetadata
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.metadata.qualifiedIndexName
import io.heapy.reflekt.metadata.qualifiedNames
import io.heapy.reflekt.metadata.snapshot
import java.util.Collections
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.PropertyReference
import kotlin.reflect.*

/** Registration closes before the maps become visible, even if a provider retains its sink. */
public class Catalog internal constructor(source: Entries, register: CatalogBuilder.() -> Unit) {
    internal constructor(register: CatalogBuilder.() -> Unit) : this(Entries(), register)

    public val types: Map<KClass<*>, TypeEntry>
    @JvmSynthetic @JvmField internal val names: Map<String, KClass<*>>
    /** All registrations in source order. The optional adapters build their own discovery views. */
    public val functions: List<FunctionEntry>
    @JvmSynthetic @JvmField internal val topLevel: Map<KDeclarationContainer, Map<String, Lazy<ClassMetadata>>>

    init {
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
        topLevel = source.topLevel.snapshot { it.snapshot() }
    }
}

// A field without a getter can share its nominal JVM signature with a real method
// or a second property. A method name cannot contain '/' before its descriptor.
internal fun CallableReference.topLevelKey(): String =
    if (this is PropertyReference) "$name/$signature" else signature

internal class Entries {
    @JvmField val types = linkedMapOf<KClass<*>, TypeEntry>()
    @JvmField val names = mutableMapOf<String, KClass<*>>()
    @JvmField val functions = mutableListOf<FunctionEntry>()
    @JvmField val topLevel = mutableMapOf<KDeclarationContainer, MutableMap<String, Lazy<ClassMetadata>>>()

    // A provider key can register more declarations during hashCode, equals or qualifiedName.
    // Finish the active map write before a nested insertion can replace or resize its bucket.
    // null is idle. The empty list marks an active write until its first deferred registration.
    private var pending: List<() -> Unit>? = null

    private inline fun publish(action: () -> Unit) {
        pending = emptyList()
        try {
            action()
            var position = 0
            while (true) (pending?.getOrNull(position++) ?: break).invoke()
        } finally {
            pending = null
        }
    }

    fun write(action: () -> Unit) {
        val later = pending
        if (later == null) publish(action)
        else if (later is ArrayList) later.add(action)
        else pending = arrayListOf(action)
    }

    // Ordinary type registration allocates no queue or closure.
    fun add(entry: TypeEntry) {
        if (pending != null) return write { insert(entry) }
        publish { insert(entry) }
    }

    private fun insert(entry: TypeEntry) {
        val type = entry.type
        val name = type.qualifiedIndexName()
        types[type] = entry
        if (name != null) names[name] = type
    }

    inline fun <T> registerTopLevel(reference: CallableReference, noinline details: (MetadataBuilder) -> Unit, prepare: () -> T): T {
        val owner = reference.owner
        val key = reference.topLevelKey()
        // Finish all reads from provider code before replacing a working declaration.
        val entry = prepare()
        val declarations = topLevel.getOrPut(owner) { LinkedHashMap() }
        // Only a published initializer may link handles.
        declarations[key] = lazy(LazyThreadSafetyMode.PUBLICATION) { buildMetadata(details) }
        return entry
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
            instance, modifiers, constructors, details)
        if (single == null && many == null) single = entry else entries().add(entry)
    }

    @Synchronized fun include(file: CatalogBuilder) {
        if (done) return
        val aggregate = entries()
        val first = file.single
        if (first != null) aggregate.add(first)
        val data = file.many ?: return
        aggregate.write {
            // Overwriting an existing type does not move it to the end of the insertion order.
            aggregate.types.putAll(data.types)
            aggregate.names.putAll(data.names)
            aggregate.functions += data.functions
            for ((key, members) in data.topLevel) {
                val declarations = aggregate.topLevel[key]
                if (declarations == null) aggregate.topLevel[key] = LinkedHashMap(members) else declarations.putAll(members)
            }
        }
    }

    @Synchronized
    override fun addFunction(function: KFunction<*>, annotations: String, signature: KType, details: (MetadataBuilder) -> Unit, typed: Boolean, completeFacade: Boolean) {
        if (done) return
        val data = entries()
        fun entry(complete: Boolean, owner: KDeclarationContainer?) =
            FunctionEntry(function, if (typed) annotations.qualifiedNames() else emptyList(),
                if (typed) signature else null, complete, owner)
        data.write {
            data.functions += if (function !is CallableReference) entry(false, null)
            else data.registerTopLevel(function, details) {
                // A custom reference may return a different owner after its signature is evaluated.
                entry(completeFacade, if (completeFacade) function.owner else null)
            }
        }
    }

    @Synchronized
    override fun addProperty(property: KProperty<*>, details: (MetadataBuilder) -> Unit) {
        if (done || property !is CallableReference) return
        val data = entries()
        data.write { data.registerTopLevel(property, details) {} }
    }
}
