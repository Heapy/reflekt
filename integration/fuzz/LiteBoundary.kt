package harness

import kotlinx.reflect.lite.full.primaryConstructor
import kotlinx.reflect.lite.jvm.kotlin as asLite

// Keep these engine differences independent of random salts and inheritance depth.
class Token(val id: Int)

open class Base {
    open fun choose(value: String) = step("base", value)
    fun choose(value: Token) = step("overload", value.id)
}

class Inherited : Base()
class Primitive { fun add(value: Int) = value + 1 }
open class Parent<V> { fun identity(value: V): V = value }
class Applied : Parent<String?>()

class Ordered<T : Comparable<T>>(val item: T) {
    constructor(first: T, second: T) : this(minOf(first, second))
}

class Mixed {
    fun mix(text: String? = step("note", "default"), vararg counts: Int) =
        step("mixed", listOf(text, counts.toList()))
}

class Specialized : Base() {
    override fun choose(value: String) = step("override", value)
}

class Envelope(val id: Int) {
    inner class Message(val index: Int = id) {
        val result = step("body", index)
    }
}

fun liteBoundary() {
    observe("liteBoundary", "overloads") {
        val methods = Specialized::class.java.asLite.members.filter { it.name == "choose" }
        val token = methods.find { it.parameters.last().type.classifier == Token::class.java.asLite }
        listOf(methods.size, token?.call(step("receiver", Specialized()), step("argument", Token(7))))
    }
    observe("liteBoundary", "ambiguous") {
        Specialized::class.java.asLite.members.single { it.name == "choose" }.call(step("receiver", Specialized()))
    }
    observe("liteBoundary", "inherited") {
        val choices = Inherited::class.java.asLite.members.filter { it.name == "choose" }
        val text = choices.single { it.parameters.last().type.classifier == String::class.java.asLite }
        listOf(choices.size, text.isOpen, text.call(Inherited(), "text"))
    }
    observe("liteBoundary", "primitive") {
        val fn = Primitive::class.java.asLite.members.single { it.name == "add" }
        fn.parameters.last().type.classifier == Int::class.java.asLite
    }
    observe("liteBoundary", "substitution") {
        val fn = Applied::class.java.asLite.members.single { it.name == "identity" }
        val arg = fn.parameters.last().type
        val text = String::class.java.asLite
        listOf(fn.returnType.classifier == text, fn.returnType.isMarkedNullable,
            arg.classifier == text, arg.isMarkedNullable, fn.call(Applied(), "text"))
    }
    observe("liteBoundary", "empty-vararg") {
        val fn = Mixed::class.java.asLite.members.single { it.name == "mix" }
        fn.callBy(mapOf(fn.parameters[0] to step("host", Mixed())))
    }
    observe("liteBoundary", "inner-default") {
        val fn = Envelope.Message::class.java.asLite.primaryConstructor!!
        fn.callBy(mapOf(fn.parameters[0] to step("host", Envelope(9)))).result
    }
    observe("liteBoundary", "inner-explicit") {
        val fn = Envelope.Message::class.java.asLite.primaryConstructor!!
        fn.call(step("host", Envelope(9)), step("argument", 5)).result
    }
    observe("liteBoundary", "constructor-parameters") {
        val owner = Ordered::class.java.asLite
        val parameter = owner.typeParameters.single()
        val primary = owner.primaryConstructor!!
        val secondary = owner.constructors.single { it.parameters.size == 2 }
        listOf(parameter.name, listOf(primary, secondary).map { constructor ->
            constructor.typeParameters.map {
                val argument = it.upperBounds.single().arguments.single().type!!
                listOf(it.name, it == parameter, argument.classifier == it)
            }
        })
    }
}
