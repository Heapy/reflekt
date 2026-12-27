package minimal

import kotlin.reflect.KClass
import kotlin.reflect.full.primaryConstructor
import kotlin.reflect.full.isSubtypeOf
import kotlin.reflect.typeOf

class Item(val id: Int = 7) {
    fun add(value: Int) = id + value
    fun <T> unfinished(value: T): Pair<T, Nothing?> = value to null
    fun <T> foreign(value: T): Pair<T, Void?> = value to null
}

private fun invoke(type: KClass<Item>): Any? {
    val item = type.primaryConstructor!!.callBy(emptyMap())
    return type.members.single { it.name == "add" }.call(item, 5)
}

private fun verifyGenericReturnTypes(type: KClass<*>) {
    fun second(name: String) = type.members.single { it.name == name }.returnType.arguments.last().type!!
    val bottom = second("unfinished")
    val foreign = second("foreign")
    check(bottom.classifier == foreign.classifier)
    check(bottom == typeOf<List<Nothing?>>().arguments.single().type)
    check(foreign == typeOf<Void?>())
    check(bottom.isSubtypeOf(typeOf<String?>()) && !foreign.isSubtypeOf(typeOf<String?>()))
}

private fun unsupported(type: KClass<*>) = type.members.any { it.name == "length" }

fun main(args: Array<String>) {
    val jars = System.getProperty("java.class.path").split(java.io.File.pathSeparator)
        .map { java.io.File(it).name }.filter { it.endsWith(".jar") }
    check(invoke(Item::class) == 12)
    verifyCachedReads()
    verifyGenericReturnTypes(Item::class)
    if (args.singleOrNull() == "full") {
        check(jars.any { it.startsWith("kotlin-reflect-") } && jars.any { it.startsWith("reflekt-fallback-") })
        check(jars.none { it.startsWith("kotlinx.reflect.lite-") || it.startsWith("reflekt-lite-") })
        check(unsupported(String::class))
        println("Full fallback OK $jars")
        return
    }
    for (prefix in listOf("kotlin-reflect-", "kotlinx.reflect.lite-", "reflekt-lite-", "reflekt-fallback-", "reflekt-dsl-")) {
        check(jars.none { it.startsWith(prefix) }) { "Unexpected $prefix on runtime classpath $jars" }
    }
    val missing = runCatching { unsupported(String::class) }.exceptionOrNull()
    check(missing is UnsupportedOperationException && "fallback.set(true)" in missing.message.orEmpty()) {
        "Expected an actionable missing-provider diagnostic, got $missing"
    }
    println("Minimal runtime OK $jars")
}
