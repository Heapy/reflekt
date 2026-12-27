package frozen

import java.io.File
import java.net.URLClassLoader
import kotlinx.reflect.lite.KClass
import kotlinx.reflect.lite.KVisibility
import kotlinx.reflect.lite.full.isAccessible
import kotlinx.reflect.lite.jvm.kotlin as asLite

class PublicView : external.JavaParent() { fun mine() = 19 }
class PrivateView : external.JavaParent() {
    private val secret = 23
    fun mine() = secret
}

private fun verify(sample: Any, type: KClass<*>, liveRevision: String?) {
    val names = type.members.map { it.name }.sorted()
    val foo = try { type.members.single { it.name == "foo" } } catch (_: IllegalArgumentException) { null }
    val expected = sample::class.members.map { it.name }.sorted()
    val overloaded = expected.count { it == "foo" } == 2
    if (liveRevision != null) check(overloaded == (liveRevision == "v2") && ("added" in expected) == overloaded)
    check(names == expected && (foo == null) == overloaded) {
        "${type.simpleName} returned $names, overloaded=${foo == null}, expected $expected, overloaded=$overloaded"
    }
    if (foo != null) check(foo.call(sample) == 1)
    if (liveRevision == "v2") check(type.members.single { it.name == "added" }.call(sample) == 7)
    if (sample is PrivateView) check(type.members.single { it.name == "secret" }.visibility == KVisibility.PRIVATE)
    check(type.members.single { it.name == "mine" }.call(sample) == if (sample is PrivateView) 23 else 19)
}

private fun access(sample: PrivateView, type: KClass<*>, plugin: ClassLoader) {
    val thread = Thread.currentThread()
    val owner = thread.contextClassLoader
    fun secret() = type.members.single { it.name == "secret" }
    fun denied() {
        val member = secret()
        check(!member.isAccessible)
        val failure = runCatching { member.call(sample) }.exceptionOrNull()
        val expected = if (thread.contextClassLoader === owner) "java.lang.IllegalAccessException"
            else "kotlin.reflect.full.IllegalCallableAccessException"
        check(failure?.javaClass?.name == expected) { "Expected $expected, received $failure" }
    }
    try {
        for (context in listOf(owner, plugin)) {
            thread.contextClassLoader = context
            denied()
            val held = secret()
            held.isAccessible = true
            try {
                check(held.call(sample) == 23)
                if (context === owner) denied()
                thread.contextClassLoader = if (context === owner) plugin else owner
                denied()
            } finally {
                thread.contextClassLoader = context
                held.isAccessible = false
            }
            denied()
        }
    } finally {
        thread.contextClassLoader = owner
    }
}

fun main(args: Array<String>) {
    val (provider, revision, first) = args
    val thread = Thread.currentThread()
    val owner = thread.contextClassLoader
    URLClassLoader(arrayOf(File(provider).toURI().toURL()), owner).use { plugin ->
        val failures = listOf(PublicView(), PrivateView()).mapNotNull { sample ->
            runCatching {
                val type = sample.javaClass.asLite
                check(type.javaClass.name == "io.heapy.reflekt.lite.IndexedClass")
                if (first == "owner") verify(sample, type, null)
                repeat(2) {
                    thread.contextClassLoader = plugin
                    verify(sample, type, revision)
                    thread.contextClassLoader = owner
                    verify(sample, type, null)
                }
                if (sample is PrivateView) access(sample, type, plugin)
            }.exceptionOrNull().also { thread.contextClassLoader = owner }
        }
        if (failures.isNotEmpty()) {
            val failure = failures.first()
            failures.drop(1).forEach(failure::addSuppressed)
            throw failure
        }
    }
}
