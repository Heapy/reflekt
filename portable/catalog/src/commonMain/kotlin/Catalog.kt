package io.heapy.reflekt.portable

import kotlin.reflect.KClass

/** Explicit roots keep the graph statically known on targets without JVM service discovery. */
public fun catalogOf(vararg roots: KClass<*>): Catalog =
    error("Apply io.heapy.reflekt.portable to the module declaring the catalog")

public class Catalog internal constructor(entries: List<Entry>) {
    private val byName = entries.associateBy(Entry::qualifiedName)
    public val types: Collection<Entry> get() = byName.values
    public operator fun get(qualifiedName: String): Entry? = byName[qualifiedName]
    public fun subtypesOf(base: KClass<*>): List<Entry> = types.filter { it.type != base && base in it.ancestors }
    public fun annotatedWith(annotation: KClass<out Annotation>): List<Entry> =
        types.filter { annotation in it.annotations }
    public operator fun plus(other: Catalog): Catalog = Catalog(types + other.types)
}

public class Entry internal constructor(
    public val type: KClass<*>,
    public val qualifiedName: String,
    public val ancestors: List<KClass<*>>,
    public val annotations: List<KClass<*>>,
    public val isData: Boolean,
    public val isObject: Boolean,
    private val factory: (() -> Any)?,
) {
    public val canCreate: Boolean get() = factory != null
    public fun create(): Any = requireNotNull(factory) { "No unambiguous default factory for $qualifiedName" }.invoke()
}

public fun generatedCatalog(vararg entries: Entry): Catalog = Catalog(entries.toList())
public fun generatedEntry(
    type: KClass<*>, name: String, parents: Array<out KClass<*>>, annotations: Array<out KClass<*>>,
    data: Boolean, singleton: Boolean, factory: (() -> Any)?,
): Entry = Entry(type, name, parents.toList(), annotations.toList(), data, singleton, factory)

public fun generatedSelection(vararg entries: Entry): List<Entry> = entries.toList()
