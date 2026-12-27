package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import java.net.URLClassLoader
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.test.Test

class InstalledClassesTest {
    @Test fun positiveTableIsBoundedAndNeverPinsAnotherLoader() {
        // Use a private copy so installing the test index cannot affect another test.
        val urls = listOf(Probe::class.java, ReflektIndex::class.java, Unit::class.java)
            .map { it.protectionDomain.codeSource.location }.toTypedArray()
        URLClassLoader(urls, ClassLoader.getPlatformClassLoader()).use { loader ->
            (loader.loadClass(Probe::class.java.name).getDeclaredConstructor().newInstance() as Runnable).run()
        }
    }

    class Probe : Runnable {
        private fun copy(parent: ClassLoader?): Class<*> =
            object : URLClassLoader(arrayOf(Probe::class.java.protectionDomain.codeSource.location), parent) {
                fun ownClass(): Class<*> = findClass(InstalledClassesTest::class.java.name)
            }.use { it.ownClass() }

        override fun run() {
            // Different array ranks give distinct JVM classes owned by the component's loader.
            val models = (1..180).map { java.lang.reflect.Array.newInstance(javaClass, *IntArray(it)).javaClass }
            val loader = javaClass.classLoader
            val foreign = listOf(String::class.java, java.sql.Date::class.java, copy(loader), copy(loader.parent))
            val classes = Class.forName("io.heapy.reflekt.index.IndexKt")
            val local = classes.getDeclaredField("local").apply { isAccessible = true }.get(null)
                as AtomicReferenceArray<*>
            val slots = 0 until local.length()
            fun index(type: Class<*>) = type.hashCode() and (local.length() - 1)
            installReflektIndex(object : ReflektIndex {
                override fun formatVersion(): Int = IndexFormat.VERSION
                override fun register(sink: IndexSink) {
                    for (type in models + foreign) sink.addType(type.kotlin, "", "", null, 0, null) {}
                }
            })
            check(indexedEntry(InstalledClassesTest::class) == null)
            for (type in foreign) check(indexedEntry(type.kotlin)?.type?.java === type)
            check(slots.all { local[it] == null })
            // Reserve a slot with a guaranteed collision before concurrent readers fill the rest.
            val first = models.groupBy(::index).values.first { it.size > 1 }.first()
            check(requireNotNull(indexedEntry(first.kotlin)) === local[index(first)])
            val entries = catalog.types
            val start = CountDownLatch(1)
            val workers = Executors.newFixedThreadPool(8)
            try {
                val jobs = models.chunked(23).map { keys ->
                    workers.submit {
                        start.await()
                        for (type in keys) check(indexedEntry(type.kotlin) === entries.getValue(type.kotlin))
                    }
                }
                start.countDown()
                for (job in jobs) job.get(30, TimeUnit.SECONDS)
            } finally {
                workers.shutdownNow()
            }
            check(local.length() == 128)
            val populated = slots.mapNotNull { local[it] as TypeEntry? }
            check(populated.size == models.map(::index).distinct().size)
            check(populated.all { it.type.java in models })
            check(local[index(first)] === entries.getValue(first.kotlin))
            for (type in models) check(indexedEntry(type.kotlin) === entries.getValue(type.kotlin))
        }
    }
}
