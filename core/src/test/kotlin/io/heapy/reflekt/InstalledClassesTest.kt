package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import java.lang.invoke.MethodHandles
import java.lang.ref.WeakReference
import java.net.URLClassLoader
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.reflect.KClass
import kotlin.test.Test

class InstalledClassesTest {
    @Test fun bootstrapEntriesUseThePrimaryRegistryWithoutASecondWeakTable() = isolated(BootProbe::class.java)
    @Test fun onlySuccessfulBootstrapMissesAreCached() = isolated(RepeatedBootMiss::class.java)
    @Test fun positiveTableIsBoundedAndNeverPinsAnotherLoader() = isolated(Probe::class.java)
    @Test fun repeatedOwnMissBypassesTheClassValueWithoutRetainingTheClass() = isolated(MissProbe::class.java)

    private fun isolated(probe: Class<out Runnable>, classValue: Boolean = true) {
        // Gradle puts the Java and Kotlin parts of the runtime in different directories.
        val index = ReflektIndex::class.java
        val publication = Class.forName(PUBLICATION_CLASS, false, index.classLoader)
        val urls = listOf(probe, index, publication, Unit::class.java)
            .map { it.protectionDomain.codeSource.location }.distinct().toTypedArray()
        val isolated = object : URLClassLoader(urls, ClassLoader.getPlatformClassLoader()) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (!classValue && name == "java.lang.ClassValue") throw ClassNotFoundException(name)
                return super.loadClass(name, resolve)
            }
        }
        isolated.use { loader ->
            (loader.loadClass(probe.name).getDeclaredConstructor().newInstance() as Runnable).run()
        }
    }

    @Test fun platformLookupsDoNotWaitForChildRegistryCreation() = isolated(PlatformMiss::class.java)

    @Test fun wrappedDirectoryEntriesCannotPoisonAClassSlot() = isolated(WrappedEntry::class.java)

    class WrappedEntry : Runnable {
        private class Mirror<T : Any>(private val source: KClass<T>) : KClass<T> by source {
            override fun equals(other: Any?) = this === other || source == other
            override fun hashCode() = source.hashCode()
        }

        override fun run() {
            // Different ranks have distinct JVM classes in the same loader. Force a cache collision.
            val (owner, other) = (1..local.length() + 1).map {
                java.lang.reflect.Array.newInstance(javaClass, *IntArray(it)).javaClass
            }.groupBy(::index).values.first { it.size > 1 }
            val mirror = Mirror(owner.kotlin)
            installReflektIndex(object : ReflektDirectory(1) {
                override fun formatVersion(): Int = IndexFormat.VERSION
                override fun file(name: String): Int = if (name == mirror.qualifiedName) 0 else -1
                override fun provider(index: Int) = object : ReflektIndex {
                    override fun formatVersion() = IndexFormat.VERSION
                    override fun register(sink: IndexSink) = sink.addType(mirror, "", "", null, 0, null) {}
                }
            })
            val entry = requireNotNull(indexedEntry(owner.kotlin))
            check(entry.type === mirror)
            val repeated = runCatching { indexedEntry(owner.kotlin) }
            val collision = runCatching { indexedEntry(other.kotlin) }
            check(repeated.getOrThrow() === entry)
            check(collision.getOrThrow() == null)
            check(indexedEntry(owner.kotlin) === entry)
        }
    }

    class PlatformMiss : Runnable {
        override fun run() {
            installReflektIndex()
            check(indexedEntry(String::class) == null)
            check(whileMonitorHeld(Registry, 5) { indexedEntry(java.sql.Timestamp::class) == null })
        }
    }

    @Test fun fixedDirectoriesMayCachePlatformMissesButNeverProviderFailures() = isolated(StablePlatform::class.java)

    class StablePlatform : Runnable {
        override fun run() {
            val owner = java.sql.Timestamp::class
            val other = java.sql.Date::class
            val error = IllegalStateException("retry")
            var calls = 0
            installReflektIndex(object : ReflektDirectory(1) {
                override fun formatVersion(): Int = IndexFormat.VERSION
                override fun hasFixedNames() = true
                override fun file(name: String): Int {
                    if (++calls == 1) throw error
                    return if (name == other.java.name) 0 else -1
                }
                override fun provider(index: Int) = object : ReflektIndex {
                    override fun formatVersion() = IndexFormat.VERSION
                    override fun register(sink: IndexSink) = sink.addType(other, "", "", null, 0, null) {}
                }
            })
            check(runCatching { indexedEntry(owner) }.exceptionOrNull() === error)
            repeat(8) { check(indexedEntry(owner) == null) }
            check(calls == 2) { "Expected one successful directory miss, got $calls attempts" }
            val entry = requireNotNull(indexedEntry(other))
            repeat(8) { check(indexedEntry(other) === entry) }
            check(calls == 3)
        }
    }

    @Test fun dynamicDirectoryCanResolveAnEarlierMissForAnyLoader() = isolated(DynamicDirectory::class.java)

    @Test fun dynamicMissesStillRetryWithoutClassValue() = isolated(DynamicDirectory::class.java, classValue = false)

    class DynamicDirectory : Runnable {
        override fun run() {
            val name = HiddenModel::class.java.name
            val child = ScopeClasses(javaClass.classLoader, name).loadClass(name)
            val types = listOf(String::class, java.sql.Date::class, javaClass.kotlin, child.kotlin)
            val failure = IllegalStateException("retry")
            var available = false
            var reads = 0
            installReflektIndex(object : ReflektDirectory(1) {
                override fun formatVersion() = IndexFormat.VERSION
                override fun file(name: String): Int {
                    if (++reads == 1) throw failure
                    return if (available) 0 else -1
                }
                override fun provider(index: Int) = object : ReflektIndex {
                    override fun formatVersion() = IndexFormat.VERSION
                    override fun register(sink: IndexSink) {
                        for (type in types) sink.addType(type, "", "", null, 0, null) {}
                    }
                }
            })
            check(runCatching { indexedEntry(String::class) }.exceptionOrNull() === failure)
            repeat(2) { for (type in types) check(indexedEntry(type) == null) }
            available = true
            val stale = types.filter { indexedEntry(it) !== requireNotNull(lookup.entry(it)) }
            check(stale.isEmpty()) { "Stale typed misses for $stale" }
            check(reads == 1 + 3 * types.size) { "A failed read, two misses and one hit per class expected, got $reads" }
        }
    }

    class RepeatedBootMiss : Runnable {
        override fun run() {
            var attempts = 0
            val error = IllegalStateException("retry")
            installReflektIndex(object : ReflektDirectory(1) {
                override fun formatVersion(): Int = IndexFormat.VERSION
                override fun hasFixedNames() = true
                override fun file(name: String): Int {
                    if (++attempts == 1) throw error
                    return -1
                }
                override fun provider(index: Int): ReflektIndex = error("No provider")
            })
            check(runCatching { indexedEntry(String::class) }.exceptionOrNull() === error)
            repeat(8) { check(indexedEntry(String::class) == null) }
            check(attempts == 2) { "Expected a retried miss, got $attempts lookups" }
            repeat(2) { check(indexedEntry(java.sql.Date::class) == null) }
            check(attempts == 3) { "The fixed platform miss must also be cached" }
        }
    }

    class BootProbe : Runnable {
        override fun run() {
            val owned = listOf(String::class, Int::class, Array<String>::class, java.lang.Thread.State::class)
            installReflektIndex(object : ReflektIndex {
                override fun formatVersion(): Int = IndexFormat.VERSION
                override fun register(sink: IndexSink) {
                    for (type in owned) sink.addType(type, "", "", null, 0, null) {}
                }
            })
            repeat(2) {
                for (type in owned) {
                    check(type.java.classLoader == null)
                    check(requireNotNull(indexedEntry(type)) === lookup.entry(type))
                }
                check(indexedEntry(java.util.concurrent.atomic.AtomicBoolean::class) == null)
            }
            val singleton = Class.forName("io.heapy.reflekt.index.InstalledClasses")
                .getDeclaredField("INSTANCE").apply { isAccessible = true }.get(null)
            // The GC may clear a reference between reading the weak table on Android
            // and dereferencing its contents. A cleared hit is never a negative result.
            val value = (singleton as ClassCache<*>)[String::class.java]
            (value as WeakReference<*>).clear()
            check(requireNotNull(indexedEntry(String::class)) === lookup.entry(String::class))
            val weak = ClassCache::class.java.getDeclaredField("weak").apply { isAccessible = true }
            check(weak.get(singleton) == null) { "Bootstrap lookups allocated a duplicate weak table" }
        }
    }

    class MissProbe : Runnable {
        override fun run() {
            val failure = IllegalStateException("retry")
            var reads = 0
            var positives = 0
            installReflektIndex(object : ReflektDirectory(1) {
                override fun formatVersion(): Int = IndexFormat.VERSION
                override fun hasFixedNames() = true
                override fun file(name: String): Int {
                    if (name == HiddenModel::class.qualifiedName) {
                        positives++
                        return 0
                    }
                    if (++reads == 1) throw failure
                    return -1
                }
                override fun provider(index: Int) = object : ReflektIndex {
                    override fun formatVersion() = IndexFormat.VERSION
                    override fun register(sink: IndexSink) {
                        sink.addType(HiddenModel::class, "", "", null, 0, null) {}
                    }
                }
            })
            val singleton = Class.forName("io.heapy.reflekt.index.InstalledClasses")
                .getDeclaredField("INSTANCE").apply { isAccessible = true }.get(null)
            val values = ClassCache::class.java.getDeclaredField("values").apply { isAccessible = true }
                .get(singleton) as ClassValue<*>
            check(runCatching { indexedEntry(javaClass.kotlin) }.exceptionOrNull() === failure)
            check(indexedEntry(javaClass.kotlin) == null && reads == 2)
            // Removing the backing value makes a repeated lookup observable without a timer.
            values.remove(javaClass)
            check(indexedEntry(javaClass.kotlin) == null && reads == 2) { "Repeated miss reached ClassValue" }
            val slot = index(javaClass)
            val marker = local[slot] as WeakReference<*>
            check(marker.get() === javaClass)
            marker.clear()
            check(indexedEntry(javaClass.kotlin) == null && reads == 3)
            check(local[slot] !== marker && resident(slot) === javaClass)
            for (foreign in foreignTypes(javaClass.classLoader)) {
                val old = reads
                repeat(2) {
                    values.remove(foreign)
                    check(indexedEntry(foreign.kotlin) == null)
                }
                check(reads == old + 2)
            }
            check((0 until local.length()).all { it == slot || local[it] == null })
            val positive = requireNotNull(indexedEntry(HiddenModel::class))
            check(positives == 1)
            values.remove(HiddenModel::class.java)
            val names = Lookup::class.java.getDeclaredField("names").apply { isAccessible = true }
                .get(lookup) as MutableMap<*, *>
            names.clear()
            check(indexedEntry(HiddenModel::class) === positive && positives == 1) { "Repeated hit reached ClassValue" }
        }
    }

    class Probe : Runnable {
        override fun run() {
            // Three colliding classes are guaranteed by the number of array ranks and slots.
            val pool = listOf(javaClass, InstalledClassesTest::class.java).flatMap { type ->
                (1..132).map { java.lang.reflect.Array.newInstance(type, *IntArray(it)).javaClass }
            }
            val (missing, other, first) = pool.groupBy(::index).values.first { it.size >= 3 }
            val models = pool - missing - other
            val foreign = foreignTypes(javaClass.classLoader)
            val bytes = HiddenModel::class.java.getResourceAsStream("HiddenModel.class")!!.use { it.readBytes() }
            val hidden = MethodHandles.lookup().defineHiddenClass(bytes, false).lookupClass()
            val hiddenTypes = listOf(hidden, java.lang.reflect.Array.newInstance(hidden, 0).javaClass)
            val slots = 0 until local.length()
            installReflektIndex(object : ReflektIndex {
                override fun formatVersion(): Int = IndexFormat.VERSION
                override fun register(sink: IndexSink) {
                    for (type in models + foreign + hiddenTypes) sink.addType(type.kotlin, "", "", null, 0, null) {}
                }
            })
            for (type in foreign) check(indexedEntry(type.kotlin)?.type?.java === type)
            check(slots.all { local[it] == null })
            val unknown = java.lang.reflect.Array.newInstance(hidden, 0, 0).javaClass
            check(indexedEntry(unknown.kotlin) == null)
            check(local[index(unknown)] == null) { "A hidden array miss occupied a local slot" }
            for (type in hiddenTypes) {
                check(indexedEntry(type.kotlin)?.type?.java === type)
                val handle = local[index(type)] ?: continue
                check(handle is WeakReference<*>) { "Strong slot for a hidden class or its array" }
                handle.clear()
            }
            check(indexedEntry(missing.kotlin) == null)
            val marker = local[index(missing)] as WeakReference<*>
            repeat(3) {
                check(indexedEntry(other.kotlin) == null)
                check(local[index(other)] === marker)
            }
            check(requireNotNull(indexedEntry(first.kotlin)) === resident(index(first)))
            check(indexedEntry(missing.kotlin) == null)
            val entries = catalog.types
            val start = CountDownLatch(1)
            val workers = Executors.newFixedThreadPool(8)
            try {
                val jobs = models.chunked(33).map { keys ->
                    workers.submit {
                        start.await()
                        for (type in keys) {
                            check(indexedEntry(type.kotlin) === entries.getValue(type.kotlin))
                            check(indexedEntry(missing.kotlin) == null)
                        }
                    }
                }
                start.countDown()
                for (job in jobs) job.get(30, TimeUnit.SECONDS)
            } finally {
                workers.shutdownNow()
            }
            check(local.length() == 128)
            val populated = slots.mapNotNull { resident(it) as TypeEntry? }
            check(populated.size == models.map(::index).distinct().size)
            check(populated.all { it.type.java in models })
            check(resident(index(first)) === entries.getValue(first.kotlin))
            for (type in models) check(indexedEntry(type.kotlin) === entries.getValue(type.kotlin))
        }
    }
}

private val local = Class.forName("io.heapy.reflekt.index.IndexKt")
    .getDeclaredField("local").apply { isAccessible = true }.get(null) as AtomicReferenceArray<*>

private fun index(type: Class<*>) = type.hashCode() and (local.length() - 1)

private fun resident(slot: Int): Any? = when (val value = local[slot]) {
    is WeakReference<*> -> value.get()
    else -> value
}

private fun foreignTypes(loader: ClassLoader): List<Class<*>> {
    val model = InstalledClassesTest::class.java
    fun copy(parent: ClassLoader?): Class<*> =
        object : URLClassLoader(arrayOf(model.protectionDomain.codeSource.location), parent) {
            fun ownClass(): Class<*> = findClass(model.name)
        }.use { it.ownClass() }
    return listOf(String::class.java, java.sql.Date::class.java, copy(loader), copy(loader.parent))
}

private class HiddenModel
