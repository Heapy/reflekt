package containers

import io.heapy.reflekt.index.ClassCache
import io.heapy.reflekt.index.IndexSink
import io.heapy.reflekt.Reflekt
import io.heapy.reflekt.index.ReflektDirectory
import io.heapy.reflekt.index.ReflektIndex
import io.heapy.reflekt.resolution.callInherited
import io.heapy.reflekt.index.installReflektIndex
import io.heapy.reflekt.index.indexedEntry
import io.heapy.reflekt.index.lookup
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.NotSerializableException
import java.io.ObjectOutputStream
import java.lang.ref.Reference
import java.lang.ref.WeakReference
import java.net.URL
import java.net.URLClassLoader
import java.util.ServiceLoader
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.jvm.internal.Reflection
import kotlin.reflect.KTypeProjection
import kotlin.reflect.full.isSubtypeOf
import kotlin.reflect.full.isSupertypeOf
import kotlin.reflect.typeOf
import io.heapy.reflekt.resolution.annotationMatches
import kotlin.reflect.full.callSuspend
import kotlin.reflect.full.callSuspendBy
import kotlin.reflect.KClass
import kotlin.reflect.KFunction
import kotlin.reflect.full.createType
import kotlin.reflect.full.findAnnotations
import kotlin.reflect.full.primaryConstructor
import kotlin.reflect.jvm.isAccessible
import kotlinx.reflect.lite.jvm.kotlin as asLite
import kotlinx.reflect.lite.jvm.kotlinPackage

private const val NAME = "minimal.Item"

private fun verify(type: KClass<*>) {
    val item = type.primaryConstructor!!.callBy(emptyMap())
    check(type.isInstance(item))
    val method = type.members.single { it.name == "add" }
    val raw: KFunction<*> = FunctionReferenceImpl(2, type.java, "add", "add(I)I", 0)
    check(raw.returnType.classifier == Int::class)
    // Leave the public flag set. Its weak identity key must not keep this plugin alive.
    method.isAccessible = true
    check(method.isAccessible && method.call(item, 3) == 10)
    val equality = type.members.single { it.name == "equals" }
    check(equality.call(item, item) == true)
    val lite = type.java.asLite
    check(lite.javaClass.name.startsWith("io.heapy.reflekt."))
    val result = lite.constructors.single().returnType
    check(result.classifier == lite && result.arguments.isEmpty())
    check(lite.members.single { it.name == "add" }.call(item, 5) == 12)
    val file = type.java.classLoader.loadClass("minimal.SharedKt")
    val facade = file.kotlinPackage
    check(facade.javaClass.name.startsWith("io.heapy.reflekt."))
    check(facade.members.single().call(3) == 4)
}

private fun delegated(plugin: ClassLoader) {
    val probe = plugin.loadClass("minimal.Delegated").getDeclaredConstructor().newInstance()
    (probe as Runnable).run()
}

private class DiscoveryLoader(jar: URL) : URLClassLoader(arrayOf(jar), ReflektIndex::class.java.classLoader) {
    var scans = 0

    override fun getResources(name: String): java.util.Enumeration<URL> {
        if (name == "META-INF/services/" + ReflektIndex::class.java.name) scans++
        return super.getResources(name)
    }
}

private fun discover(plugin: ClassLoader) {
    check(Reflekt.findClass(NAME)?.java?.classLoader === plugin)
}

private fun discovery(jar: URL, verify: (DiscoveryLoader) -> Unit): WeakReference<ClassLoader> {
    val thread = Thread.currentThread()
    val host = thread.contextClassLoader
    DiscoveryLoader(jar).use { plugin ->
        try {
            thread.contextClassLoader = plugin
            verify(plugin)
            check(plugin.scans > 0)
            return WeakReference(plugin)
        } finally {
            thread.contextClassLoader = host
        }
    }
}

private fun rejectSerialization(owner: KClass<*>, sibling: KClass<*>) {
    val method = owner.members.single { it.name == "add" }
    val item = owner.java.getDeclaredConstructor().newInstance()
    val other = sibling.java.getDeclaredConstructor().newInstance()
    method.isAccessible = true
    val error = runCatching {
        ObjectOutputStream(ByteArrayOutputStream()).use { it.writeObject(method) }
    }.exceptionOrNull()
    check(error is NotSerializableException && error.message == method.javaClass.name)
    val typed = method as (Any, Int) -> Int
    check(typed(item, 5) == 12 && method.call(item, 3) == 10 && method.isAccessible)
    check(runCatching { method.call(other, 1) }.exceptionOrNull() is IllegalArgumentException)
}

private fun exercise(jar: URL, sharedReferences: Boolean): List<WeakReference<ClassLoader>> {
    val thread = Thread.currentThread()
    val host = thread.contextClassLoader
    check(Reflekt.findClass(NAME) == null)
    URLClassLoader(arrayOf(jar), host).use { left ->
        URLClassLoader(arrayOf(jar), host).use { right ->
            val one = left.loadClass(NAME).kotlin
            val two = right.loadClass(NAME).kotlin
            check(one != two)
            val a: KFunction<*> = FunctionReferenceImpl(2, one.java, "add", "add(I)I", 0)
            val b: KFunction<*> = FunctionReferenceImpl(2, two.java, "add", "add(I)I", 0)
            val foreign = a.parameters
            check(foreign != b.parameters)
            val own = two.java.getDeclaredConstructor().newInstance()
            val swapped = mapOf(foreign[0] to own, foreign[1] to 3)
            check(runCatching { b.callBy(swapped) }.exceptionOrNull() is IllegalArgumentException)
            delegated(left)
            delegated(right)
            verify(one)
            verify(two)
            try {
                thread.contextClassLoader = right
                if (sharedReferences) rejectSerialization(one, two)
                for (loader in listOf(left, right, left)) {
                    thread.contextClassLoader = loader
                    val expected = if (loader === left) one else two
                    check(Reflekt.findClass(NAME) == expected)
                    check(Reflekt.inPackage("minimal").single { it.qualifiedName == NAME } == expected)
                    check(Reflekt.subtypesOf(Any::class).single { it.qualifiedName == NAME } == expected)
                    verify(expected)
                }
            } finally {
                thread.contextClassLoader = host
            }
            check(Reflekt.findClass(NAME) == null)
            return listOf(WeakReference(left), WeakReference(right))
        }
    }
}

// Android before API 34 lacks ClassValue. Exercise the packaged libraries under that constraint.
class WithoutClassValues(
    private val jar: URL, private val pending: MutableList<WeakReference<*>>,
) : Runnable {
    override fun run() {
        var misses = 0
        val absent = object : ClassCache<Any?>() {
            override fun compute(type: Class<*>): Any? {
                misses++
                return null
            }
        }
        repeat(2) { check(absent[javaClass] == null) }
        check(misses == 2)
        val type = requireNotNull(Reflekt.findClass("demo.Changing"))
        val instance = type.constructors.single().call(42)
        check(type.members.single { it.name == "initial" }.call(instance) == 42)
        val lite = type.java.asLite
        check(lite.javaClass.name.startsWith("io.heapy.reflekt."))
        check(lite.members.single { it.name == "initial" }.call(instance) == 42)
        val miss = discovery(jar) { check(Reflekt.findClass("minimal.Absent") == null) }
        val direct = kotlinClassOnly()
        val indexes = mutableListOf<WeakReference<*>>()
        val indexed = discovery(jar) {
            discover(it)
            delegated(it)
            savedArgumentKeys(it)
            indexes += WeakReference(lookup)
        }
        awaitCollection(indexes + miss)
        // Without ClassValue, Full's own class-keyed cache can keep the raw KClass alive until host shutdown.
        val full = javaClass.classLoader.getResource("kotlin/reflect/full/KClasses.class") != null
        if (!full || direct.get() == null) awaitCollection(listOf(direct, indexed))
        pending += direct
        pending += indexed
    }

    // A caller can keep the callable and its keys for longer than a weak directory.
    private fun savedArgumentKeys(loader: DiscoveryLoader) {
        val type = loader.loadClass(NAME)
        val item = type.getDeclaredConstructor().newInstance()
        val raw: KFunction<*> = FunctionReferenceImpl(2, type, "add", "add(I)I", 0)
        val keys = raw.parameters
        val args = mapOf(keys[0] to item, keys[1] to 3)
        check(raw.callBy(args) == 10)
        val scans = loader.scans
        awaitCollection(listOf(WeakReference(lookup)))
        check(raw.callBy(args) == 10)
        check(loader.scans > scans)
        check(keys == raw.parameters && keys.hashCode() == raw.parameters.hashCode())
    }

    private fun kotlinClassOnly(): WeakReference<ClassLoader> = DiscoveryLoader(jar).use {
        check(it.loadClass(NAME).kotlin.qualifiedName == NAME)
        WeakReference(it)
    }
}

private fun urls(path: String = System.getProperty("java.class.path")) =
    path.split(File.pathSeparator).map { File(it).toURI().toURL() }

private fun withoutClassValues(jar: URL): List<WeakReference<*>> {
    val pending = mutableListOf<WeakReference<*>>()
    val isolated = object : URLClassLoader(urls().toTypedArray(), ClassLoader.getPlatformClassLoader()) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (name == "java.lang.ClassValue") throw ClassNotFoundException(name)
            return super.loadClass(name, resolve)
        }
    }
    isolated.use {
        val target = it.loadClass(WithoutClassValues::class.java.name)
            .getDeclaredConstructor(URL::class.java, List::class.java).newInstance(jar, pending)
        (target as Runnable).run()
    }
    println("Runtime without ClassValue OK")
    return pending + WeakReference(isolated)
}

class HostOptions(val size: Int = 1)

// A reference emitted in a plugin must bind parameters of a declaration in its host.
class PluginReference : Runnable {
    private fun parameter(type: KClass<*>) = type.primaryConstructor!!.parameters.single()

    override fun run() {
        val parameter = parameter(HostOptions::class)
        val constructor = ::HostOptions
        check(constructor.javaClass.classLoader === javaClass.classLoader)
        check(HostOptions::class.java.classLoader !== javaClass.classLoader)
        val actual = constructor.callBy(mapOf(parameter to 5))
        check(actual.size == 5) { "Foreign registry lost the host parameter, received ${actual.size}" }
    }
}

private fun pluginLoader(probe: Class<*>) =
    object : URLClassLoader(arrayOf(probe.protectionDomain.codeSource.location), probe.classLoader) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (name != probe.name && !name.startsWith(probe.name + "$")) return super.loadClass(name, resolve)
            val type = findLoadedClass(name) ?: findClass(name)
            if (resolve) resolveClass(type)
            return type
        }
    }

private fun pluginReference(): WeakReference<ClassLoader> {
    val probe = PluginReference::class.java
    pluginLoader(probe).use {
        val target = it.loadClass(probe.name).getDeclaredConstructor().newInstance()
        (target as Runnable).run()
        return WeakReference(it)
    }
}

class ForeignCache : ClassCache<Any>() {
    override fun compute(type: Class<*>): Any = this to type
}

private fun cacheOwner(key: Class<*>): WeakReference<ClassLoader> {
    val probe = ForeignCache::class.java
    pluginLoader(probe).use {
        val cache = it.loadClass(probe.name).getDeclaredConstructor().newInstance() as ClassCache<*>
        // Keep both the cache and its key alive while checking their value can be released.
        awaitCollection(listOf(cachedValue(cache, key)))
        Reference.reachabilityFence(cache)
        return WeakReference(it)
    }
}

private fun cachedValue(cache: ClassCache<*>, key: Class<*>): WeakReference<Any> {
    val value = checkNotNull(cache[key])
    check(value === cache[key])
    return WeakReference(value)
}

private fun foreignCaches() {
    val parent = HostOptions::class.java
    val sibling = pluginLoader(parent).use { it.loadClass(parent.name) }
    val keys = listOf(parent, sibling, Any::class.java)
    awaitCollection(keys.map(::cacheOwner))
    // Foreign classes must outlive the cache loaders, even after the sibling loader closed.
    Reference.reachabilityFence(keys)
}

class FallbackProbe(private val target: Class<*>, private val split: Boolean) : Runnable {
    private fun expectSplitDiagnostic(operation: () -> Any?) {
        val failure = runCatching(operation).exceptionOrNull()
        check(failure is KotlinReflectionNotSupportedError && "kotlin-stdlib" in failure.message.orEmpty()) {
            "Expected a diagnostic about the shared stdlib, got $failure"
        }
    }

    override fun run() {
        val type = target.kotlin
        check(indexedEntry(type) == null)
        val method = FunctionReferenceImpl(1, target, "doubled", "doubled()I", 0)
        if (split) {
            expectSplitDiagnostic { callInherited(method, arrayOf(null), null) }
            expectSplitDiagnostic { type.members }
            expectSplitDiagnostic { type.findAnnotations<Deprecated>() }
            expectSplitDiagnostic { type.createType(annotations = listOf(Deprecated("test"))) }
            return
        }
        check(type.findAnnotations<Deprecated>().isEmpty())
        check(type.createType(annotations = listOf(Deprecated("test"))).classifier == type)
        val item = type.primaryConstructor!!.call(21)
        check(callInherited(method, arrayOf(item), null) == 42)
        val parent = target.classLoader.loadClass("minimal.FallbackHostKt")
        val labels = FunctionReferenceImpl(0, parent, "unindexedLabels", "unindexedLabels()V", 1)
        val label = target.classLoader.loadClass("minimal.Label").asSubclass(Annotation::class.java)
        val child = Reflection.typeOf(target.classLoader.loadClass("minimal.TextContainer"))
        fun base(argument: kotlin.reflect.KType) = Reflection.typeOf(
            target.classLoader.loadClass("minimal.Container"), KTypeProjection.invariant(argument),
        )
        val found = runCatching { annotationMatches(labels, label.kotlin).map { label.getMethod("value").invoke(it) } }
        val subtype = runCatching { child.isSubtypeOf(base(typeOf<String>())) }
        check(found.getOrNull() == listOf("before", "after") && subtype.getOrNull() == true) {
            "Child fallback provider failed for annotations=$found subtype=$subtype"
        }
        check(base(typeOf<String>()).isSupertypeOf(child))
        check(!child.isSubtypeOf(base(typeOf<Int>())))
        val top = FunctionReferenceImpl(1, parent, "unindexedIncrement", "unindexedIncrement(I)I", 1)
        val probe: suspend () -> Unit = {
            for ((function, value) in listOf(method to item, top to 41)) {
                function.isAccessible = true
                check(function.isAccessible)
                check(function.callSuspend(value) == 42)
                check(function.callSuspendBy(mapOf(function.parameters.single() to value)) == 42)
                function.isAccessible = false
                check(!function.isAccessible)
            }
        }
        var result: Result<Unit>? = null
        probe.startCoroutine(Continuation(EmptyCoroutineContext) { result = it })
        checkNotNull(result).getOrThrow()
        check(type.members.single { it.name == "doubled" }.call(item) == 42)
    }
}

private fun minimalHost() = urls().filterNot {
    it.path.contains("/kotlin-reflect-") || it.path.contains("/reflekt-fallback-")
}

class FirstIndexedLookup(private val constructed: Runnable) : Runnable {
    override fun run() {
        val sources = ServiceLoader.load(ReflektIndex::class.java, javaClass.classLoader).toList()
        val keys = mutableListOf<String>()
        val observer = object : ReflektDirectory(0) {
            override fun formatVersion() = sources.first().formatVersion()
            override fun provider(index: Int): ReflektIndex = error("No files")
            override fun file(name: String): Int {
                keys += name
                return -1
            }
        }
        installReflektIndex(*sources.toTypedArray(), observer)
        val type = javaClass.classLoader.loadClass("demo.Changing").kotlin
        check(indexedEntry(type)?.type == type)
        check(type.isInstance(type.constructors.single().call(42)))
        constructed.run()
        // Positive control, performed on the same Full mirror after the indexed call.
        check(type.qualifiedName == "demo.Changing")
        check(keys == listOf("demo.Changing"))
        // Full and the stdlib can disagree on JVM void and hidden lambda classes.
        for (special in listOf(Void.TYPE.kotlin, Runnable {}.javaClass.kotlin, Map.Entry::class, IntArray::class)) {
            keys.clear()
            lookup.entry(special)
            check(keys == listOfNotNull(special.qualifiedName)) { "Directory keys $keys for $special" }
        }
    }
}

private fun firstIndexedLookup(classpath: String): WeakReference<ClassLoader> {
    val files = minimalHost() + urls(classpath)
    val loader = object : URLClassLoader(files.toTypedArray(), ClassLoader.getPlatformClassLoader()) {
        fun hasFullMetadata() = findLoadedClass("kotlin.reflect.jvm.internal.KClassImpl\$Data") != null
    }
    loader.use {
        val afterCall = Runnable { check(!loader.hasFullMetadata()) { "Indexed lookup initialized Full metadata" } }
        val probe = it.loadClass(FirstIndexedLookup::class.java.name).getDeclaredConstructor(Runnable::class.java)
        (probe.newInstance(afterCall) as Runnable).run()
        check(loader.hasFullMetadata()) { "Direct name lookup did not exercise Full" }
    }
    return WeakReference(loader)
}

private fun childFallback(jar: URL, classpath: String): List<WeakReference<ClassLoader>> {
    val dependencies = urls(classpath)
    val full = dependencies.single { it.path.contains("/kotlin-reflect-") }
    val base = minimalHost()
    val thread = Thread.currentThread()
    val original = thread.contextClassLoader
    // Put the provider in the child, then in the host, then isolate Full from the shared stdlib.
    return listOf(listOf(full), dependencies, emptyList()).flatMap { shared ->
        URLClassLoader((base + shared).toTypedArray(), ClassLoader.getPlatformClassLoader()).use { host ->
            URLClassLoader((dependencies - shared.toSet() + jar).toTypedArray(), host).use { plugin ->
                thread.contextClassLoader = host
                try {
                    delegated(plugin)
                    val probe = host.loadClass(FallbackProbe::class.java.name)
                        .getDeclaredConstructor(Class::class.java, Boolean::class.java)
                        .newInstance(plugin.loadClass("minimal.Unindexed"), shared.isEmpty())
                    (probe as Runnable).run()
                    listOf(WeakReference<ClassLoader>(plugin), WeakReference<ClassLoader>(host))
                } finally {
                    thread.contextClassLoader = original
                }
            }
        }
    }
}

class ParentTypeLookup : Runnable {
    override fun run() {
        val generated = ServiceLoader.load(ReflektIndex::class.java, javaClass.classLoader).first()
        installReflektIndex(object : ReflektIndex by generated {
            override fun register(sink: IndexSink) {
                sink.addType(java.sql.Date::class, "", "", null, 0, null) {}
                sink.addType(String::class, "", "", null, 0, null) {}
            }
        })
        val boot = requireNotNull(indexedEntry(String::class))
        repeat(3) {
            check(indexedEntry(String::class) === boot)
            check(indexedEntry(Thread.State::class) == null)
        }
        check(java.sql.Timestamp::class.java.classLoader === ClassLoader.getPlatformClassLoader())
        check(indexedEntry(java.sql.Timestamp::class) == null)
        check(indexedEntry(java.sql.Date::class)?.type == java.sql.Date::class)
        val lite = java.sql.Date::class.java.asLite
        check(lite.javaClass.name.startsWith("io.heapy.reflekt."))
        check(java.sql.Date::class.java.asLite === lite)
    }
}

private fun isolatedRuntime(): WeakReference<ClassLoader> {
    URLClassLoader(minimalHost().toTypedArray(), ClassLoader.getPlatformClassLoader()).use { loader ->
        val target = loader.loadClass(ParentTypeLookup::class.java.name).getDeclaredConstructor().newInstance()
        (target as Runnable).run()
        return WeakReference(loader)
    }
}

fun main(args: Array<String>) {
    val jar = File(args[0]).toURI().toURL()
    foreignCaches()
    val android = withoutClassValues(jar)
    val discovered = discovery(jar) { plugin ->
        discover(plugin)
        val scans = plugin.scans
        awaitCollection(listOf(WeakReference(Any())))
        discover(plugin)
        check(plugin.scans == scans) { "A live plugin repeated discovery after GC: $scans -> ${plugin.scans}" }
    }
    val loaders = android + exercise(jar, args[2].toBooleanStrict()) + discovered + pluginReference() +
        isolatedRuntime() + firstIndexedLookup(args[1])
    awaitCollection(loaders + childFallback(jar, args[1]))
    println("Loader isolation OK")
}

private fun awaitCollection(references: List<WeakReference<*>>) {
    repeat(40) {
        System.gc()
        if (references.all { it.get() == null }) return
        Thread.sleep(25)
    }
    error("References retained after GC at positions " + references.indices.filter { references[it].get() != null })
}
