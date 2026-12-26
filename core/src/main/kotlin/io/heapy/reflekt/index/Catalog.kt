package io.heapy.reflekt.index

import io.heapy.reflekt.*
import io.heapy.reflekt.metadata.ClassMetadata
import io.heapy.reflekt.metadata.immutableCopy
import kotlin.reflect.*

/** Only snapshots escape registration, even if an external provider retains its sink. */
public class Catalog internal constructor(register: CatalogBuilder.() -> Unit) {
    public val types: Map<KClass<*>, TypeEntry>
    internal val names: Map<String, KClass<*>>
    public val functions: List<FunctionEntry>
    internal val facades: Map<KDeclarationContainer, List<KFunction<*>>>
    public val declarations: List<KFunction<*>>
    internal val topLevel: Map<KDeclarationContainer, Map<String, Lazy<ClassMetadata>>>

    init {
        val source = CatalogBuilder().apply(register)
        types = source.types.snapshot()
        names = source.names.snapshot()
        functions = source.functions.immutableCopy()
        facades = source.facades.snapshot { it.immutableCopy() }
        declarations = source.declarations.immutableCopy()
        topLevel = source.topLevel.snapshot { it.snapshot() }
    }

    public val packages: Map<String, List<KClass<*>>> by lazy {
        types.keys.groupBy { it.java.packageName }.snapshot { it.immutableCopy() }
    }

    public val annotated: Map<String, List<KClass<*>>> by lazy {
        val groups = mutableMapOf<String, MutableList<KClass<*>>>()
        for (entry in types.values) {
            for (name in entry.annotations.distinct()) groups.getOrPut(name, ::mutableListOf).add(entry.type)
        }
        groups.snapshot { it.immutableCopy() }
    }

    public val subtypes: Hierarchy by lazy { Hierarchy(types.values) }
}

private fun <K, V> Map<K, V>.snapshot(): Map<K, V> = snapshot { it }

private inline fun <K, V, R> Map<K, V>.snapshot(transform: (V) -> R): Map<K, R> = when (size) {
    0 -> emptyMap()
    1 -> entries.first().let { mapOf(it.key to transform(it.value)) }
    else -> buildMap(size) { for ((key, value) in this@snapshot) put(key, transform(value)) }
}

internal class CatalogBuilder : IndexSink {
    val types = linkedMapOf<KClass<*>, TypeEntry>()
    val names = mutableMapOf<String, KClass<*>>()
    val functions = mutableListOf<FunctionEntry>()
    val facades = mutableMapOf<KDeclarationContainer, MutableList<KFunction<*>>>()
    val declarations = mutableListOf<KFunction<*>>()
    val topLevel = mutableMapOf<KDeclarationContainer, MutableMap<String, Lazy<ClassMetadata>>>()

    override fun addType(
        type: KClass<*>, annotations: String, ancestors: String, instance: (() -> Any)?,
        modifiers: Int, constructors: ((MetadataBuilder) -> Unit)?, details: (MetadataBuilder) -> Unit,
    ) {
        add(TypeEntry(type, annotations.lines().filter(String::isNotEmpty).immutableCopy(), ancestors.lines().filter(String::isNotEmpty).immutableCopy(),
            instance, ClassModifiers(modifiers), constructors, details))
    }

    private fun add(entry: TypeEntry) {
        val type = entry.type
        types[type] = entry
        type.qualifiedName?.let { names[it] = type }
    }

    fun include(file: Catalog) {
        file.types.values.forEach(::add)
        functions += file.functions
        declarations += file.declarations
        for ((key, members) in file.facades) facades.getOrPut(key, ::mutableListOf).addAll(members)
        for ((key, members) in file.topLevel) topLevel.getOrPut(key, ::mutableMapOf).putAll(members)
    }

    override fun addFunction(function: KFunction<*>, annotations: String, signature: KType, details: (MetadataBuilder) -> Unit, typed: Boolean, completeFacade: Boolean) {
        registerTopLevel(function, details)
        if (completeFacade && function is kotlin.jvm.internal.CallableReference) {
            facades.getOrPut(function.owner, ::mutableListOf).add(function)
        }
        declarations += function
        if (typed) functions += FunctionEntry(function, annotations.lines().filter(String::isNotEmpty).immutableCopy(), signature)
    }

    override fun addProperty(property: KProperty<*>, details: (MetadataBuilder) -> Unit) = registerTopLevel(property, details)

    private fun registerTopLevel(reference: KCallable<*>, details: (MetadataBuilder) -> Unit) {
        if (reference is kotlin.jvm.internal.CallableReference) {
            topLevel.getOrPut(reference.owner, ::mutableMapOf)[reference.signature] = lazy { buildMetadata(details) }
        }
    }
}
