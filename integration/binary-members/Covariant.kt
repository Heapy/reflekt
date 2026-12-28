package frozen

import kotlin.reflect.*
import kotlin.reflect.full.*
import shared.*

class Redundant : Base(), Contract
class Inverted : Contract, Base()
interface Mixed : Contract, Narrow
interface Flipped : Narrow, Contract
class JsonCodec : Codec {
    override fun <R> encode(value: R): String = "json:$value"
    override fun <E : Comparable<E>> render(value: List<E?>) = value.joinToString()
    override fun <V : CharSequence> encode(value: V, salt: Int) = "$salt:$value"
}
class ChildCodec : CodecBase(), Codec

class Rebound<B> : Captured<B> {
    override fun <U : Comparable<U>> pair(input: Pair<B, U?>) = input.toString()
}

interface Distinct : ByNumber, ByText

internal fun covariant() {
    val result = Rebound::class.memberFunctions.filter { it.name == "pair" }.map {
        val sample = Rebound<String>()
        val input = "text" to 7
        check(it.callBy(it.parameters.zip(listOf(sample, input)).toMap()) == "(text, 7)")
        (it.returnType.classifier as KClass<*>).simpleName
    }
    println("captured " + result.sortedBy { it })
    val overloads = Distinct::class.memberFunctions.filter { it.name == "accept" }
    println("distinct " + overloads.map {
        (it.typeParameters.single().upperBounds.single().classifier as KClass<*>).simpleName
    }.sortedBy { it })
    for (sample in listOf(Redundant(), Inverted())) {
        val method = sample::class.memberFunctions.single { it.name == "make" }
        check(method.call(sample) == "result")
        check(method.callBy(mapOf(method.parameters.single() to sample)) == "result")
        val property = sample::class.memberProperties.single { it.name == "token" }
        check(property.call(sample) == "value")
    }
    for (type in listOf(Redundant::class, Inverted::class, Mixed::class, Flipped::class)) {
        val members = type.members.filter { it.name == "make" || it.name == "token" }
        println("covariant " + type.simpleName + " " + members.map {
            listOf(it.name, (it.returnType.classifier as KClass<*>).simpleName,
                it.isAbstract, it.annotations.filterIsInstance<Mark>().singleOrNull()?.value)
        }.sortedBy { it.toString() })
    }
    for (sample in listOf(JsonCodec(), ChildCodec())) {
        val type = sample::class
        val methods = type.memberFunctions.filter { it.name == "encode" || it.name == "render" }
        println("generic " + type.simpleName + " " + methods.map {
            val result = when {
                it.name == "render" -> it.call(sample, listOf(7, null))
                it.parameters.size == 3 -> it.call(sample, "abc", 11)
                else -> it.call(sample, 7)
            }
            listOf(it.name, it.parameters.size, (it.returnType.classifier as KClass<*>).simpleName, result)
        }.sortedBy { it.toString() })
    }
}
