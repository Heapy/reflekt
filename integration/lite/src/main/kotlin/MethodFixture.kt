package lite

import kotlinx.reflect.lite.KProperty
import kotlinx.reflect.lite.jvm.javaField
import kotlinx.reflect.lite.jvm.javaMethod
import kotlinx.reflect.lite.jvm.kotlin
import kotlinx.reflect.lite.jvm.kotlinFunction
import kotlinx.reflect.lite.jvm.kotlinProperty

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

class ExtensionFirst {
    val String.note: Int get() = length
    val note = 7
}

class FieldFirst {
    val note = 8
    val String.note: Int get() = length
}

open class FieldParent { val inherited = 3 }

class CompanionFields : FieldParent() {
    val String.note get() = length
    val computed get() = 4
    companion object Storage {
        @JvmField val note = 9
        @JvmField val computed = 10
        @JvmField val inherited = 11
        @JvmField val plain = 12
    }
}

fun compareFieldHandles(indexed: Boolean) {
    for ((owner, expected) in listOf(ExtensionFirst() to 7, FieldFirst() to 8)) {
        val field = owner.javaClass.getDeclaredField("note")
        val property = checkNotNull(field.kotlinProperty)
        check(property.javaClass.name.startsWith("io.heapy.reflekt.") == indexed)
        if (!indexed && owner is ExtensionFirst) {
            // Lite 1.2.0-RC picks the extension by declaration order.
            check(property.parameters.size == 2 && property.javaField == null)
            check(runCatching { property.call(owner) }.exceptionOrNull() is IllegalArgumentException)
        } else {
            check(property.parameters.size == 1 && property.javaField == field)
            check(property.call(owner) == expected)
        }
    }

    for ((index, name) in listOf("note", "computed", "inherited", "plain").withIndex()) {
        val field = CompanionFields::class.java.getDeclaredField(name)
        val property = field.kotlinProperty
        if (indexed) {
            checkNotNull(property) { name }
            check(property.javaClass.name.startsWith("io.heapy.reflekt."))
            check(property.parameters.size == 1 && property.javaField == field) { name }
            check(property.call(CompanionFields.Storage) == 9 + index) { name }
        } else {
            // Lite searches the enclosing class and can even attach its field to an inherited property.
            when (name) {
                "note" -> check(property?.parameters?.size == 2 && property.javaField == null)
                "computed" -> check(property?.call(CompanionFields()) == 4 && property.javaField == null)
                "inherited" -> check(property?.call(CompanionFields()) == 3 && property.javaField == field)
                "plain" -> check(property == null)
            }
        }
    }

    val storage = CompanionFields.Storage::class.java.kotlin
    val direct = storage.members.single { it.name == "plain" } as KProperty<*>
    if (indexed) {
        check(direct.javaField == CompanionFields::class.java.getDeclaredField("plain"))
        check(direct.call(CompanionFields.Storage) == 12)
    } else {
        check(direct.javaField == null)
        val failure = runCatching { direct.call(CompanionFields.Storage) }.exceptionOrNull()
        check(failure?.javaClass?.simpleName == "KotlinReflectionInternalError")
    }
}

fun compareMethodHandles(indexed: Boolean) {
    compareFieldHandles(indexed)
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
