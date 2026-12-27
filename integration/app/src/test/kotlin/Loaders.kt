package containers

import io.heapy.reflekt.index.IndexSink
import io.heapy.reflekt.Reflekt
import io.heapy.reflekt.index.ReflektIndex
import io.heapy.reflekt.runtime.callInherited
import io.heapy.reflekt.index.installReflektIndex
import io.heapy.reflekt.index.indexedEntry
import java.io.File
import java.lang.ref.WeakReference
import java.net.URL
import java.net.URLClassLoader
import java.util.ServiceLoader
import kotlin.jvm.internal.FunctionReferenceImpl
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

private fun exercise(jar: URL): List<WeakReference<ClassLoader>> {
    val thread = Thread.currentThread()
    val host = thread.contextClassLoader
    check(Reflekt.findClass(NAME) == null)
    URLClassLoader(arrayOf(jar), host).use { left ->
        URLClassLoader(arrayOf(jar), host).use { right ->
            val one = left.loadClass(NAME).kotlin
            val two = right.loadClass(NAME).kotlin
            check(one != two)
            delegated(left)
            delegated(right)
            verify(one)
            verify(two)
            try {
                for (loader in listOf(left, right, left)) {
                    thread.contextClassLoader = loader
                    val expected = if (loader === left) one else two
                    check(Reflekt.findClass(NAME) == expected)
                    check(Reflekt.inPackage("minimal").single { it.qualifiedName == NAME } == expected)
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
class WithoutClassValues : Runnable {
    override fun run() {
        val type = requireNotNull(Reflekt.findClass("demo.Changing"))
        val instance = type.constructors.single().call(42)
        check(type.members.single { it.name == "initial" }.call(instance) == 42)
        val lite = type.java.asLite
        check(lite.javaClass.name.startsWith("io.heapy.reflekt."))
        check(lite.members.single { it.name == "initial" }.call(instance) == 42)
    }
}

private fun urls(path: String = System.getProperty("java.class.path")) =
    path.split(File.pathSeparator).map { File(it).toURI().toURL() }

private fun withoutClassValues() {
    val isolated = object : URLClassLoader(urls().toTypedArray(), ClassLoader.getPlatformClassLoader()) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (name == "java.lang.ClassValue") throw ClassNotFoundException(name)
            return super.loadClass(name, resolve)
        }
    }
    isolated.use {
        val target = it.loadClass(WithoutClassValues::class.java.name).getDeclaredConstructor().newInstance()
        (target as Runnable).run()
    }
    println("Runtime without ClassValue OK")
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

private fun pluginReference(): WeakReference<ClassLoader> {
    val probe = PluginReference::class.java
    val plugin = object : URLClassLoader(arrayOf(probe.protectionDomain.codeSource.location), probe.classLoader) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (name != probe.name && !name.startsWith(probe.name + "$")) return super.loadClass(name, resolve)
            val type = findLoadedClass(name) ?: findClass(name)
            if (resolve) resolveClass(type)
            return type
        }
    }
    plugin.use {
        val target = it.loadClass(probe.name).getDeclaredConstructor().newInstance()
        (target as Runnable).run()
        return WeakReference(it)
    }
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
        check(type.members.single { it.name == "doubled" }.call(item) == 42)
    }
}

private fun minimalHost() = urls().filterNot {
    it.path.contains("/kotlin-reflect-") || it.path.contains("/reflekt-fallback-")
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
            }
        })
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
    withoutClassValues()
    val jar = File(args[0]).toURI().toURL()
    val loaders = exercise(jar) + pluginReference() + isolatedRuntime() + childFallback(jar, args[1])
    repeat(40) {
        System.gc()
        if (loaders.all { it.get() == null }) {
            println("Loader isolation OK")
            return
        }
        Thread.sleep(25)
    }
    error("Unloaded applications retained at loader positions " + loaders.indices.filter { loaders[it].get() != null })
}
