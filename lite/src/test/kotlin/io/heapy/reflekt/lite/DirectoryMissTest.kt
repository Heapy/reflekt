package io.heapy.reflekt.lite

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import java.net.URLClassLoader
import kotlin.test.Test

class DirectoryMissTest {
    @Test fun anEarlierMissDoesNotHideThePublishedAdapter() {
        // Each probe owns a registry and starts before any catalog has been published.
        val entries = listOf(Probe::class.java, IndexedClass::class.java, ReflektIndex::class.java,
            Class.forName("io.heapy.reflekt.index.Publication"), Class.forName("io.heapy.reflekt.runtime.ClassOperationsKt"),
            kotlinx.reflect.lite.KClass::class.java, Class.forName("kotlin.metadata.jvm.KotlinClassMetadata"), Unit::class.java)
        val urls = entries.map { it.protectionDomain.codeSource.location }.distinct().toTypedArray()
        URLClassLoader(urls, ClassLoader.getPlatformClassLoader()).use { loader ->
            (loader.loadClass(Probe::class.java.name).getDeclaredConstructor().newInstance() as Runnable).run()
        }
    }

    class Probe : Runnable {
        class Delayed
        class CatalogOnly

        override fun run() {
            var available = false
            val types = listOf(Delayed::class, CatalogOnly::class)
            installReflektIndex(object : ReflektDirectory(1) {
                override fun formatVersion() = IndexFormat.VERSION
                override fun file(name: String) = if (available && name == Delayed::class.qualifiedName) 0 else -1
                override fun provider(index: Int) = object : ReflektIndex {
                    override fun formatVersion() = IndexFormat.VERSION
                    override fun register(sink: IndexSink) {
                        for (type in types) sink.addType(type, "", "", null, 0, null) {}
                    }
                }
            })
            repeat(2) { for (type in types) check(liteClass(type.java) !is IndexedClass<*>) }
            available = true
            check(indexedEntry(Delayed::class) != null)
            val found = liteClass(Delayed::class.java)
            check(found is IndexedClass<*>) { "Adapter missed the newly available entry" }
            check(liteClass(CatalogOnly::class.java) !is IndexedClass<*>)
            check(CatalogOnly::class in indexedLookup(javaClass).all.types)
            val published = liteClass(CatalogOnly::class.java)
            check(published is IndexedClass<*>) { "Adapter missed catalog publication" }
            check(liteClass(Delayed::class.java) === found)
            check(liteClass(CatalogOnly::class.java) === published)
        }
    }
}
