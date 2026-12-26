package io.heapy.reflekt

import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import kotlin.jvm.internal.ClassBasedDeclarationContainer
import kotlin.reflect.KClass

/** Build-time input to the Gradle linker. The runtime never reads annotations to locate an index. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
annotation class ReflektIndexMetadata(val format: Int, val names: String = "")

/** Gradle generates a name switch and direct constructor calls for each group of source files. */
abstract class ReflektDirectory(val size: Int) : ReflektIndex {
    abstract fun file(name: String): Int
    abstract fun provider(index: Int): ReflektIndex
    final override fun register(sink: IndexSink) {
        repeat(size) { provider(it).apply { validateFormat() }.register(sink) }
    }
}

internal class Lookup(private val providers: List<ReflektIndex>) {
    init { providers.forEach(ReflektIndex::validateFormat) }
    private val files = IdentityHashMap<ReflektDirectory, MutableMap<Int, Catalog>>()
    private val names = mutableMapOf<String, TypeEntry>()
    // The stdlib can create a fresh KClass wrapper on every conversion. Its JVM class is canonical.
    private val loaded = ConcurrentHashMap<Class<*>, TypeEntry>()
    private val linked = providers.all { it is ReflektDirectory }

    // Load in service order even when individual files were requested in a different order.
    // Reusing the entries preserves KParameter identity and the ownership of access grants.
    private val complete = lazy(this) {
        val result = Catalog(emptyList())
        for (provider in providers) {
            val opened = files[provider]
            if (provider is ReflektDirectory && opened != null) {
                repeat(provider.size) { position ->
                    val file = opened[position]
                    if (file == null) provider.provider(position).apply { validateFormat() }.register(result)
                    else result.include(file)
                }
            } else provider.register(result)
        }
        files.clear()
        names.clear()
        loaded.clear()
        result
    }
    val all get() = complete.value

    fun entry(type: KClass<*>): TypeEntry? {
        if (!linked || complete.isInitialized()) return all.types[type]
        if (type is ClassBasedDeclarationContainer) loaded[type.jClass]?.let { return it }
        val name = type.qualifiedName ?: return null
        return resolve(name)?.takeIf { it.type == type }
    }

    fun find(name: String): KClass<*>? =
        if (!linked || complete.isInitialized()) all.names[name] else resolve(name)?.type

    @Synchronized
    private fun resolve(name: String): TypeEntry? {
        if (complete.isInitialized()) return all.names[name]?.let { all.types[it] }
        names[name]?.let { return it }
        for (index in providers.indices.reversed()) {
            val directory = providers[index] as ReflektDirectory
            val position = directory.file(name)
            if (position < 0) continue
            val group = files.getOrPut(directory, ::mutableMapOf)
            val file = group.getOrPut(position) { Catalog(listOf(directory.provider(position))) }
            for ((type, entry) in file.types) {
                type.qualifiedName?.let { names[it] = entry }
                loaded[type.java] = entry
            }
            return names[name]
        }
        return null
    }
}
