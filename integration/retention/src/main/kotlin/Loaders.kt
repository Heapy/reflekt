package stress

import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.index.indexedEntry
import io.heapy.reflekt.index.lookup
import io.heapy.reflekt.resolution.uniqueMember
import java.net.URL
import java.net.URLClassLoader
import kotlin.reflect.KClass
import kotlin.reflect.jvm.isAccessible
import kotlinx.reflect.lite.full.isAccessible as liteAccessible
import kotlinx.reflect.lite.jvm.kotlin as asLite
import kotlinx.reflect.lite.jvm.kotlinPackage as asLitePackage

const val NAME = "payload.Owner"

fun child(jar: URL) = URLClassLoader(arrayOf(jar), Thread.currentThread().contextClassLoader)

fun <T> withContextLoader(loader: ClassLoader, action: () -> T): T {
    val thread = Thread.currentThread()
    val before = thread.contextClassLoader
    return try {
        thread.contextClassLoader = loader
        action()
    } finally {
        thread.contextClassLoader = before
    }
}

/** Force both lazy directory lookup and eager discovery, in either order. */
fun inspect(loader: ClassLoader, tag: String, discover: Boolean): TypeEntry = withContextLoader(loader) {
    val registry = lookup
    if (discover) registry.all
    val type = checkNotNull(registry.find(NAME))
    check(type.java.classLoader === loader)
    val entry = checkNotNull(indexedEntry(type))
    check(entry === registry.entry(type) && entry === registry.all.types[type])
    // Build the guarded name table on a long-lived host thread before releasing the loader.
    val privateView = checkNotNull(entry.uniqueMember("secret", invoke = false))
    check(!privateView.isAccessible)
    verify(type, tag)
    verifyPackage(type)
    entry
}

fun verifyPackage(type: KClass<*>) {
    val facade = type.java.classLoader.loadClass("payload.OwnerKt")
    val member = facade.asLitePackage.members.single { it.name == "makeOwner" }
    check(member.javaClass.name.startsWith("io.heapy.reflekt."))
    check(member.call("payload")?.javaClass === type.java)
}

fun retainLiteView(type: KClass<*>): Any {
    val secret = type.java.asLite.members.single { it.name == "secret" }
    check(!secret.liteAccessible)
    secret.liteAccessible = true
    check(secret.liteAccessible)
    return secret
}

private fun verify(type: KClass<*>, tag: String) {
    val owner = type.constructors.single().call(tag)
    check(owner.javaClass === type.java)
    val members = type.members
    val secret = members.single { it.name == "secret" }
    check(!secret.isAccessible)
    secret.isAccessible = true
    check(secret.callBy(mapOf(secret.parameters.first() to owner)) == "!$tag")
    val echo = members.single { it.name == "echo" }
    check(echo.parameters.last().type.classifier == String::class)
    check(echo.returnType.classifier == String::class && echo.call(owner, tag) == tag)
    val values = members.single { it.name == "values" }
    check(values.returnType.arguments.single().type?.classifier == String::class)
    check(values.call(owner) == listOf(tag))
    // A public access key is held weakly, even when its flag remains set.
    values.isAccessible = true
    check(values.isAccessible)

    val lite = type.java.asLite
    check(lite.javaClass.name.startsWith("io.heapy.reflekt."))
    val adapted = lite.members
    val hidden = adapted.single { it.name == "secret" }
    check(!hidden.liteAccessible)
    hidden.liteAccessible = true
    check(hidden.call(owner, "#") == "#$tag")
    val forwarded = adapted.single { it.name == "echo" }
    check(forwarded.returnType.classifier == String::class.java.asLite)
    check(forwarded.call(owner, tag) == tag)
}
