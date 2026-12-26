package lite

import kotlinx.reflect.lite.jvm.javaMethod
import kotlinx.reflect.lite.jvm.kotlinFunction

class MethodProbe : Comparable<MethodProbe> {
    @JvmOverloads fun greet(name: String, prefix: String = ">") = prefix + name
    @JvmSynthetic fun internalApi(value: Int) = value
    @JvmName("renamedJvm") fun renamed(value: String) = value
    companion object {
        @JvmStatic fun staticApi(value: Int) = value
    }
    fun echo(value: Int) = value
    fun echo(value: String) = value
    override fun compareTo(other: MethodProbe) = 0
}

@JvmOverloads fun fileGreet(name: String, prefix: String = ">") = prefix + name

fun compareMethodHandles(indexed: Boolean) {
    val api = MethodProbe::class.java
    val file = Class.forName("lite.MethodFixtureKt")
    val text = String::class.java
    val greet = api.getDeclaredMethod("greet", text, text)
    val short = api.getDeclaredMethod("greet", text)
    val fileGreet = file.getDeclaredMethod("fileGreet", text, text)
    val fileShort = file.getDeclaredMethod("fileGreet", text)
    val compare = api.getDeclaredMethod("compareTo", api)
    val bridge = api.getDeclaredMethod("compareTo", Any::class.java)
    val synthetic = api.getDeclaredMethod("internalApi", Int::class.java)
    val renamed = api.getDeclaredMethod("renamedJvm", text)
    val static = api.getDeclaredMethod("staticApi", Int::class.java)
    val echoes = listOf(api.getDeclaredMethod("echo", Int::class.java), api.getDeclaredMethod("echo", text))
    check(bridge.isBridge && synthetic.isSynthetic && !synthetic.isBridge)
    for (method in listOf(greet, compare, synthetic, fileGreet)) {
        val function = checkNotNull(method.kotlinFunction)
        check(function.javaMethod == method)
        if (indexed) check(function.javaClass.name.startsWith("io.heapy.reflekt."))
    }
    check(static.kotlinFunction?.javaMethod?.declaringClass == MethodProbe.Companion::class.java)
    if (indexed) {
        check(short.kotlinFunction == null && fileShort.kotlinFunction == null && bridge.kotlinFunction == null)
        check(renamed.kotlinFunction?.name == "renamed" && renamed.kotlinFunction?.javaMethod == renamed)
        for ((method, argument) in echoes.zip(listOf(42, "text"))) {
            val function = checkNotNull(method.kotlinFunction)
            check(function.javaClass.name.startsWith("io.heapy.reflekt."))
            check(function.javaMethod == method && function.call(MethodProbe(), argument) == argument)
        }
    } else {
        // Native Lite 1.2.0-RC matches by name. These controls document the deliberate Full-compatible fixes.
        check(short.kotlinFunction?.javaMethod == greet && fileShort.kotlinFunction?.javaMethod == fileGreet)
        check(bridge.kotlinFunction?.javaMethod == compare && renamed.kotlinFunction == null)
        check(echoes.map { it.kotlinFunction?.javaMethod }.distinct().single() in echoes)
    }
    println("lite JVM mappings OK")
}
