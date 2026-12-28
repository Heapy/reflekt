package consumer

import java.io.File
import kotlin.reflect.KClass
import kotlin.reflect.full.primaryConstructor

class Item(val number: Int = 7)

private fun instantiate(type: KClass<Item>): Item {
    val constructor = type.primaryConstructor!!
    check(constructor.javaClass.name.startsWith("io.heapy.reflekt."))
    return constructor.callBy(emptyMap())
}

private fun length(type: KClass<*>): Boolean = type.members.any { it.name == "length" }

fun accepts(value: Any) = Item::class.isInstance(value)

fun main(args: Array<String>) {
    check(accepts(Item()) && !accepts("wrong"))
    val compiler = args[0]
    val full = args[1].toBooleanStrict()
    val lite = args[2].toBooleanStrict()
    val jars = System.getProperty("java.class.path").split(File.pathSeparator)
        .map { File(it).name }.filter { it.endsWith(".jar") }
    println("Runtime $jars")
    fun expect(prefix: String, present: Boolean = true) {
        check(jars.count { it.startsWith("$prefix-") } == if (present) 1 else 0) { prefix }
    }
    expect("reflekt-core")
    expect("reflekt-runtime")
    expect("reflekt-dsl", false)
    expect("reflekt-fallback", full)
    expect("kotlin-reflect", full)
    expect("reflekt-lite", lite)
    expect("kotlinx.reflect.lite", lite)
    expect("kotlin-metadata-jvm", lite)
    check(jars.none { it.startsWith("reflekt-compiler-") || it.startsWith("reflekt-gradle-plugin-") })
    check(("kotlin-reflect-$compiler.jar" in jars) == full)
    check(("kotlin-metadata-jvm-$compiler.jar" in jars) == lite)
    fun available(name: String) = try {
        Class.forName(name)
        true
    } catch (_: ClassNotFoundException) {
        false
    }
    check(available("kotlin.reflect.jvm.internal.KClassImpl") == full)
    check(available("kotlinx.reflect.lite.KClass") == lite)
    check(instantiate(Item::class).number == 7)
    check(liteInvocation(Item::class.java) == lite)
    val fetched = runCatching { length(String::class) }
    if (full) check(fetched.getOrThrow()) else {
        val missing = fetched.exceptionOrNull()
        check(missing is UnsupportedOperationException && "fallback.set(true)" in missing.message.orEmpty())
    }
    println("ADAPTERS $compiler full=$full lite=$lite")
}
