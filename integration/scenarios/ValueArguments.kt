package cases.valueslots

import kotlin.reflect.*
import kotlin.reflect.full.*

private var calls = 0
private var inits = 0

@JvmInline value class Id(val value: Int) {
    init { inits++; require(value > 0) }
}
@JvmInline value class Label(val value: String)
@JvmInline value class Token(val value: String?)
@JvmInline value class Flag(val value: Boolean)
@JvmInline value class Letter(val value: Char)
@JvmInline value class Generic<T>(val value: T)
@JvmInline value class Nested(val id: Id)
@JvmInline value class KeyArray(val value: IntArray)

class ValueArguments {
    fun key(x: Id): Int { calls++; return x.value }
    fun text(x: Label): String { calls++; return x.value }
    fun nullable(x: Token): String? { calls++; return x.value }
    fun option(x: Id?): Int? { calls++; return x?.value }
    fun optionText(x: Label?): String? { calls++; return x?.value }
    fun default(x: Id = Id(7)): Int { calls++; return x.value }
    fun flag(x: Flag): Boolean { calls++; return x.value }
    fun letter(x: Letter): Int { calls++; return x.value.code }
    fun generic(x: Generic<String>): String? { calls++; return x.value }
    fun nested(x: Nested): Int { calls++; return x.id.value }
    fun array(x: KeyArray): Int { calls++; return x.value.size }
    fun unsigned(x: UInt): UInt { calls++; return x }
    var value: Id = Id(10)
        set(v) { calls++; field = v }
}

class ValueConstructor(val id: Id) { init { calls++ } }

private fun record(label: String, action: () -> Any?) {
    calls = 0
    inits = 0
    val result = try { action().toString() } catch (e: Throwable) {
        "${e.javaClass.simpleName}(${e.cause?.javaClass?.simpleName})"
    }
    println("case value-argument $label $result calls=$calls inits=$inits")
}

fun compareValueArguments(type: KClass<*>, constructor: KClass<*>) {
    val receiver = ValueArguments()
    for ((name, valid) in listOf(
        "key" to Id(9), "text" to Label("ok"), "nullable" to Token(null), "option" to Id(10),
        "optionText" to Label("test"), "default" to Id(11), "flag" to Flag(true), "letter" to Letter('a'),
        "generic" to Generic("word"), "nested" to Nested(Id(23)), "array" to KeyArray(intArrayOf(3)), "unsigned" to 7u,
    )) {
        val fn = type.memberFunctions.single { it.name == name }
        for ((i, value) in listOf(null, "wrong", 1, valid).withIndex()) {
            record("$name $i call") { fn.call(receiver, value) }
            record("$name $i by") { fn.callBy(fn.parameters.zip(listOf(receiver, value)).toMap()) }
            record("$name $i typed") { (fn as Function2<Any?, Any?, Any?>)(receiver, value) }
        }
        if (name == "default") record("omitted") { fn.callBy(mapOf(fn.parameters.first() to receiver)) }
    }
    val property = type.memberProperties.single() as KMutableProperty1<Any?, Any?>
    val ctor = constructor.constructors.single()
    for ((i, value) in listOf(null, "wrong", 1, Id(16)).withIndex()) {
        record("set $i") { property.set(receiver, value); receiver.value.value }
        record("setter $i") { property.setter.call(receiver, value); receiver.value.value }
        record("ctor $i") { (ctor.call(value) as ValueConstructor).id.value }
        record("ctor-typed $i") { ((ctor as Function1<Any?, Any?>)(value) as ValueConstructor).id.value }
    }
}
