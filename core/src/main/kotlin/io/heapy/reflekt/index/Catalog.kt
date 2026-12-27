package io.heapy.reflekt.index

import io.heapy.reflekt.*
import io.heapy.reflekt.metadata.ClassMetadata
import io.heapy.reflekt.metadata.immutableCopy
import io.heapy.reflekt.metadata.snapshot
import java.util.Collections
import java.util.StringTokenizer
import kotlin.reflect.*

/** Registration closes before the maps become visible, even if a provider retains its sink. */
public class Catalog internal constructor(register: CatalogBuilder.() -> Unit) {
    public val types: Map<KClass<*>, TypeEntry>
    internal val names: Map<String, KClass<*>>
    public val functions: List<FunctionEntry>
    internal val facades: Map<KDeclarationContainer, List<KFunction<*>>>
    public val declarations: List<KFunction<*>>
    internal val topLevel: Map<KDeclarationContainer, Map<String, Lazy<ClassMetadata>>>

    init {
        val source = Entries()
        CatalogBuilder(source).apply(register).close()
        types = Collections.unmodifiableMap(source.types)
        names = Collections.unmodifiableMap(source.names)
        functions = Collections.unmodifiableList(source.functions)
        facades = source.facades.immutableGroups()
        declarations = Collections.unmodifiableList(source.declarations)
        topLevel = source.topLevel.snapshot { it.snapshot() }
    }

    private fun <K, T> Map<K, List<T>>.immutableGroups(): Map<K, List<T>> = snapshot { it.immutableCopy() }

    public val packages: Map<String, List<KClass<*>>> by lazy {
        types.keys.groupBy { it.java.packageName }.immutableGroups()
    }

    public val annotated: Map<String, List<KClass<*>>> by lazy {
        val groups = mutableMapOf<String, MutableList<KClass<*>>>()
        for (entry in types.values) {
            for (name in entry.annotations.distinct()) groups.getOrPut(name, ::mutableListOf).add(entry.type)
        }
        groups.immutableGroups()
    }

    public val subtypes: Hierarchy by lazy { Hierarchy(types.values) }
}

internal class Entries {
    @JvmField val types = linkedMapOf<KClass<*>, TypeEntry>()
    @JvmField val names = mutableMapOf<String, KClass<*>>()
    @JvmField val functions = mutableListOf<FunctionEntry>()
    @JvmField val facades = mutableMapOf<KDeclarationContainer, MutableList<KFunction<*>>>()
    @JvmField val declarations = mutableListOf<KFunction<*>>()
    @JvmField val topLevel = mutableMapOf<KDeclarationContainer, MutableMap<String, Lazy<ClassMetadata>>>()

    fun add(entry: TypeEntry) {
        val type = entry.type
        types[type] = entry
        type.qualifiedName?.let { names[it] = type }
    }
}

internal class CatalogBuilder(private var many: Entries? = null) : IndexSink {
    // A one-type file needs no tables. The aggregate supplies its own upfront.
    private var single: TypeEntry? = null
    private var done = false

    @Synchronized fun close(): CatalogBuilder {
        done = true
        return this
    }

    private fun entries(): Entries = many ?: Entries().also { data ->
        single?.let(data::add)
        single = null
        many = data
    }

    fun find(name: String): TypeEntry? {
        val data = many ?: return single?.takeIf { it.type.qualifiedName == name }
        return data.names[name]?.let { data.types[it] }
    }

    @Synchronized
    override fun addType(
        type: KClass<*>, annotations: String, ancestors: String, instance: (() -> Any)?,
        modifiers: Int, constructors: ((MetadataBuilder) -> Unit)?, details: (MetadataBuilder) -> Unit,
    ) {
        if (done) return
        val entry = TypeEntry(type, annotations.names(), ancestors.names(),
            instance, ClassModifiers(modifiers), constructors, details)
        if (single == null && many == null) single = entry else entries().add(entry)
    }

    @Synchronized fun include(file: CatalogBuilder) {
        if (done) return
        val aggregate = entries()
        file.single?.let(aggregate::add)
        val data = file.many ?: return
        data.types.values.forEach(aggregate::add)
        aggregate.functions += data.functions
        aggregate.declarations += data.declarations
        for ((key, members) in data.facades) aggregate.facades.getOrPut(key, ::mutableListOf).addAll(members)
        for ((key, members) in data.topLevel) aggregate.topLevel.getOrPut(key, ::mutableMapOf).putAll(members)
    }

    @Synchronized
    override fun addFunction(function: KFunction<*>, annotations: String, signature: KType, details: (MetadataBuilder) -> Unit, typed: Boolean, completeFacade: Boolean) {
        if (done) return
        val data = entries()
        registerTopLevel(function, details)
        if (completeFacade && function is kotlin.jvm.internal.CallableReference) {
            data.facades.getOrPut(function.owner, ::mutableListOf).add(function)
        }
        data.declarations += function
        if (typed) data.functions += FunctionEntry(function, annotations.names(), signature)
    }

    @Synchronized
    override fun addProperty(property: KProperty<*>, details: (MetadataBuilder) -> Unit) {
        if (!done) registerTopLevel(property, details)
    }

    private fun registerTopLevel(reference: KCallable<*>, details: (MetadataBuilder) -> Unit) {
        if (reference is kotlin.jvm.internal.CallableReference) {
            entries().topLevel.getOrPut(reference.owner, ::mutableMapOf)[reference.signature] = lazy { buildMetadata(details) }
        }
    }

    // Skip empty segments without loading the Kotlin line parser for every JVM application.
    private fun String.names(): List<String> {
        if (isEmpty()) return emptyList()
        val tokens = StringTokenizer(this, "\r\n")
        return when (val size = tokens.countTokens()) {
            0 -> emptyList()
            1 -> listOf(tokens.nextToken())
            else -> Collections.unmodifiableList(List(size) { tokens.nextToken() })
        }
    }
}
