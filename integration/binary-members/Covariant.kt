package frozen

import kotlin.reflect.*
import kotlin.reflect.full.*
import shared.*

class Redundant : Base(), Contract
class Inverted : Contract, Base()
interface Mixed : Contract, Narrow
interface Flipped : Narrow, Contract
interface MixedMarker : Contract, Narrow, java.io.Serializable
interface FlippedMarker : java.io.Serializable, Narrow, Contract
class WithMarker : Rule, Implementation(), java.io.Serializable
class MarkerBefore : java.io.Serializable, Implementation(), Rule
class WithIncomplete : Rule, Incomplete()
class IncompleteFirst : Incomplete(), Rule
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

interface FirstThenSecond : First, Indirect, java.io.Serializable
interface SecondThenFirst : Indirect, First, java.io.Serializable
interface ProjectedSecond : First, Projected<List<String>, String>

private fun projections() {
    fun List<Annotation>.mark() = filterIsInstance<Mark>().single().value
    val owners = listOf(FirstThenSecond::class, SecondThenFirst::class, ProjectedSecond::class,
        Position32::class, Position33::class, Position64::class)
    for (type in owners) {
        val members = type.members
        val items = members.single { it.name == "items" } as KProperty<*>
        val lookup = members.single { it.name == "lookup" }
        val slot = lookup.parameters.last()
        check(items.returnType.arguments.single().type == typeOf<String>())
        check(lookup.returnType == typeOf<String>())
        println("projection " + type.simpleName + " " + listOf(
            items.annotations.mark(), items.getter.annotations.mark(), lookup.annotations.mark(), slot.name, slot.annotations.mark()))
    }
}

interface Recursive<out T> : WideResult<Recursive<Any>>, NarrowResult<Recursive<String>>
interface Mutual<out T> : WideResult<Peer<Any>>, NarrowResult<Peer<String>>
interface Peer<out T> : WideResult<Mutual<Any>>, NarrowResult<Mutual<String>>
interface External : WideResult<Packet<Any>>, NarrowResult<Packet<String>>

private fun recursiveResults() {
    for (owner in listOf(Recursive::class, Mutual::class, Peer::class, External::class)) {
        for (name in listOf("item", "fetch")) {
            val result = owner.members.single { it.name == name }
            check(result.returnType.arguments.single().type == typeOf<String>())
            val label = result.annotations.filterIsInstance<Mark>().single().value
            println("recursive ${owner.simpleName} $name $label")
        }
    }
}

class ArrayChild : ArrayBase<String>()
class BoxedChild : ArrayBase<Int>()

private fun projectedArrays(owner: KClass<*>, receiver: Any, flat: KType, nested: KType) {
    for (name in listOf("echo", "nested")) {
        val fn = owner.members.single { it.name == name }
        val expected = if (name == "echo") flat else nested
        check(fn.parameters.last().type == expected && fn.returnType == expected)
    }
    val sum = owner.members.single { it.name == "wide" }.call(receiver, 1, 2, arrayOf<Any>("x"))
    println("projected-array " + owner.simpleName + " " + sum)
}

interface BoundedLast<T : CharSequence> : GeneralResult, VariableResult<T>
interface BoundedFirst<T : CharSequence> : VariableResult<T>, GeneralResult
interface BottomLast : TextResult, BottomResult
interface BottomFirst : BottomResult, TextResult
interface NullableBottomLast : OptionalTextResult, OptionalBottomResult
interface NullableBottomFirst : OptionalBottomResult, OptionalTextResult

private fun resultClassifiers() {
    val owners = listOf(BoundedLast::class, BoundedFirst::class, BottomLast::class, BottomFirst::class,
        NullableBottomLast::class, NullableBottomFirst::class)
    for (owner in owners) {
        val members = owner.members
        for (name in listOf("read", "data")) {
            val type = members.single { it.name == name }.returnType
            val classifier = when (val key = type.classifier) {
                is KTypeParameter -> key.name
                is KClass<*> -> key.qualifiedName
                else -> error("Missing result classifier")
            }
            println("specific-result " + listOf(owner.simpleName, name, classifier, type.isMarkedNullable))
        }
    }
}

// Only the new declaration is an override. The old JVM descriptor is unchanged.
class LocalInput : EvolvingInput<String>() {
    /* OVERRIDE */ fun pick(value: String): String = "child:$value"
}

internal fun covariant() {
    val options = LocalInput::class.members.filter { it.name == "pick" }
    val local = options.single { it.parameters.last().type == typeOf<String>() }
    println("rebound " + listOf(options.size, local.returnType == typeOf<String>(), local.call(LocalInput(), "x")))
    resultClassifiers()
    projectedArrays(ArrayChild::class, ArrayChild(), typeOf<Array<String>>(), typeOf<Array<Array<String>>>())
    projectedArrays(BoxedChild::class, BoxedChild(), typeOf<Array<Int>>(), typeOf<Array<Array<Int>>>())
    recursiveResults()
    projections()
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
    for (type in listOf(Redundant::class, Inverted::class, Mixed::class, Flipped::class, MixedMarker::class, FlippedMarker::class)) {
        val members = type.members.filter { it.name == "make" || it.name == "token" }
        println("covariant " + type.simpleName + " " + members.map {
            listOf(it.name, (it.returnType.classifier as KClass<*>).simpleName,
                it.isAbstract, it.annotations.filterIsInstance<Mark>().singleOrNull()?.value)
        }.sortedBy { it.toString() })
    }
    for (type in listOf(WithMarker::class, MarkerBefore::class, WithIncomplete::class, IncompleteFirst::class)) {
        val members = type.members
        val annotations = listOf("ping", "value").map { name ->
            members.single { it.name == name }.annotations.filterIsInstance<Mark>().single().value
        }
        println("intersection " + type.simpleName + " " + annotations)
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

typealias Callback = String.(Int) -> String
interface ReceiverLeaf : ReceiverArgument<Callback>
interface ReceiverGeneric<X> : ReceiverArgument<Callback>
interface OrdinaryLeaf : ReceiverArgument<(String, Int) -> String>
interface SameModule<T> {
    val handler: T
    val certain: T & Any
    fun pass(callback: T): T
    val transform: T.(Int) -> T
    val nested: List<T.(Int) -> T>
    fun <U> certainPair(x: Pair<String.(Int) -> Unit, U & Any>): Pair<String.(Int) -> Unit, U & Any>
}
interface SameLeaf : SameModule<Callback>

fun inspectCallbacks() {
    println("receiver-argument outside " + excluded.outsideReceiverTypes())
    val parent = ReceiverLeaf::class.supertypes.single { it.arguments.isNotEmpty() }
    val implied = ReceiverLeaf::class.allSupertypes.single { it.arguments.isNotEmpty() }
    println("receiver-argument literal " + listOf(parent, implied).map {
        it.arguments.single().type!!.hasAnnotation<ExtensionFunctionType>()
    })
    for (owner in listOf(ReceiverLeaf::class, ReceiverGeneric::class, OrdinaryLeaf::class, SameLeaf::class)) {
        val fields = owner.memberProperties
        val callable = owner.memberFunctions.single { it.name == "pass" }
        val transform = fields.single { it.name == "transform" }.returnType
        val pair = owner.memberFunctions.single { it.name == "certainPair" }
        val argument = owner.supertypes.single { it.arguments.isNotEmpty() }.arguments.single().type!!
        val slots = listOf(fields.single { it.name == "handler" }.returnType,
            fields.single { it.name == "certain" }.returnType, callable.returnType, callable.parameters.last().type,
            transform, fields.single { it.name == "nested" }.returnType.arguments.single().type!!,
            transform.arguments.first().type!!, pair.returnType.arguments.first().type!!,
            pair.parameters.last().type.arguments.first().type!!, argument)
        val raw = typeOf<(String, Int) -> String>()
        val equivalent = listOf(slots.first(), slots.last()).map {
            it == raw && raw == it && it.hashCode() == raw.hashCode()
        }
        println("receiver-argument ${owner.simpleName} " + slots.map { it.hasAnnotation<ExtensionFunctionType>() } + equivalent)
    }
}
