package minimal

import kotlin.reflect.KClass
import kotlin.reflect.KMutableProperty
import kotlin.reflect.full.findAnnotation
import kotlin.reflect.full.findAnnotations
import kotlin.reflect.full.hasAnnotation
import kotlin.reflect.full.memberExtensionProperties
import kotlin.reflect.full.memberProperties
import kotlin.reflect.full.primaryConstructor
import kotlin.reflect.full.isSubtypeOf
import kotlin.reflect.typeOf

@Repeatable
annotation class Mark(val label: String)

@Repeatable
private annotation class HiddenMark(val label: String)

class LocalTagged {
    @Mark("x") @Mark("y")
    @HiddenMark("first") @HiddenMark("second")
    fun read(@Mark("p") @Mark("q") input: String): String = input
}

private fun indexedRepeatables(type: KClass<*>) {
    val function = type.members.single { it.name == "read" }
    check(function.findAnnotations<Mark>().map { it.label } == listOf("x", "y"))
    check(function.findAnnotations(Mark::class) == listOf(Mark("x"), Mark("y")))
    check(function.findAnnotations<HiddenMark>().map { it.label } == listOf("first", "second"))
    check(function.parameters.last().findAnnotations<Mark>().map { it.label } == listOf("p", "q"))
    check(function.parameters.first().findAnnotations<Mark>().isEmpty())
    check(function.findAnnotations<Tagged.Tag>().isEmpty())
}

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

private fun repeatable(type: KClass<*>) {
    val function = type.members.single { it.name == "run" }
    val methods = function.findAnnotations<Tagged.Tag>().map { it.value }
    val parameters = function.parameters.last().findAnnotations(Tagged.Tag::class).map { it.value }
    check(methods == listOf("a", "b") && parameters == listOf("first", "second")) {
        "Unindexed repeatable annotations: $methods / $parameters"
    }
}

@setparam:Tagged.SetterMark("top")
var markedTop = 0

class MarkedSetters {
    @setparam:Tagged.SetterMark("member")
    var member = 0

    @setparam:Tagged.SetterMark("extension")
    var String.note: Int
        get() = length
        set(value) { member = value }
}

private fun setterAnnotations(type: KClass<*>) {
    val properties = listOf(type.memberProperties.single() to "member", ::markedTop to "top",
        type.memberExtensionProperties.single() to "extension")
    for ((property, label) in properties) {
        val parameter = (property as KMutableProperty<*>).setter.parameters.last()
        check(parameter.javaClass.name.startsWith("io.heapy.reflekt."))
        check(parameter.annotations.filterIsInstance<Tagged.SetterMark>().single().value == label)
        check(parameter.findAnnotation<Tagged.SetterMark>()?.value == label)
        check(parameter.hasAnnotation<Tagged.SetterMark>())
        check(parameter.findAnnotations<Tagged.SetterMark>().single().value == label)
    }
}

private fun unsupported(type: KClass<*>) = type.members.any { it.name == "length" }

fun main(args: Array<String>) {
    val jars = System.getProperty("java.class.path").split(java.io.File.pathSeparator)
        .map { java.io.File(it).name }.filter { it.endsWith(".jar") }
    check(invoke(Item::class) == 12)
    verifyCachedReads()
    indexedRepeatables(LocalTagged::class)
    verifyGenericReturnTypes(Item::class)
    if (args.singleOrNull() == "full") {
        check(jars.any { it.startsWith("kotlin-reflect-") } && jars.any { it.startsWith("reflekt-fallback-") })
        check(jars.none { it.startsWith("kotlinx.reflect.lite-") || it.startsWith("reflekt-lite-") })
        check(unsupported(String::class))
        repeatable(Tagged::class)
        setterAnnotations(MarkedSetters::class)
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
