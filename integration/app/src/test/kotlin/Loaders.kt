package containers

import io.heapy.reflekt.Reflekt
import java.lang.ref.WeakReference
import java.net.URL
import java.net.URLClassLoader
import kotlin.reflect.KClass
import kotlin.reflect.full.primaryConstructor
import kotlinx.reflect.lite.jvm.kotlin as asLite
import kotlinx.reflect.lite.jvm.kotlinPackage

private const val NAME = "minimal.Item"

private fun verify(type: KClass<*>) {
    val item = type.primaryConstructor!!.callBy(emptyMap())
    check(type.isInstance(item))
    val method = type.members.single { it.name == "add" }
    check(method.call(item, 3) == 10)
    val equality = type.members.single { it.name == "equals" }
    check(equality.call(item, item) == true)
    val lite = type.java.asLite
    check(lite.javaClass.name.startsWith("io.heapy.reflekt."))
    check(lite.members.single { it.name == "add" }.call(item, 5) == 12)
    val file = type.java.classLoader.loadClass("minimal.SharedKt")
    val facade = file.kotlinPackage
    check(facade.javaClass.name.startsWith("io.heapy.reflekt."))
    check(facade.members.single().call(3) == 4)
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

fun main(args: Array<String>) {
    val loaders = exercise(java.io.File(args.single()).toURI().toURL())
    repeat(40) {
        System.gc()
        if (loaders.all { it.get() == null }) {
            println("Loader isolation OK")
            return
        }
        Thread.sleep(25)
    }
    error("Unloaded application retained after closing both class loaders")
}
