package io.heapy.reflekt.portable

import kotlin.reflect.KClass

/** Explicit roots keep the graph statically known on targets without JVM service discovery. */
fun catalogOf(vararg roots: KClass<*>): Catalog =
    error("Apply io.heapy.reflekt.portable to the module declaring the catalog")

class Catalog internal constructor(entries: List<Entry>) {
    private val byName = entries.associateBy(Entry::qualifiedName)
    val types get() = byName.values
    operator fun get(qualifiedName: String) = byName[qualifiedName]
    fun subtypesOf(base: KClass<*>) = types.filter { it.type != base && base in it.ancestors }
    fun annotatedWith(annotation: KClass<out Annotation>) = types.filter { annotation in it.annotations }
    operator fun plus(other: Catalog) = Catalog(types + other.types)
}

class Entry internal constructor(
    val type: KClass<*>, val qualifiedName: String,
    val ancestors: List<KClass<*>>, val annotations: List<KClass<*>>,
    val isData: Boolean, val isObject: Boolean, private val factory: (() -> Any)?,
) {
    val canCreate get() = factory != null
    fun create(): Any = requireNotNull(factory) { "No unambiguous default factory for $qualifiedName" }.invoke()
}

fun generatedCatalog(vararg entries: Entry) = Catalog(entries.toList())
fun generatedEntry(
    type: KClass<*>, name: String, parents: Array<out KClass<*>>, annotations: Array<out KClass<*>>,
    data: Boolean, singleton: Boolean, factory: (() -> Any)?,
) = Entry(type, name, parents.toList(), annotations.toList(), data, singleton, factory)

fun generatedSelection(vararg entries: Entry) = entries.toList()
