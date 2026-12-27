package cases

import kotlin.reflect.*
import kotlin.reflect.full.*

@JvmRecord
data class RecordEntry(val id: String, val values: List<String>)

class ShoppingCart {
    var items: MutableList<String> = mutableListOf()
        set(value) {
            field = value
            writes++
        }
    var writes = 0
}

class ArraySignatures {
    fun <T> concrete(names: Array<String>, item: T) = names.size to item
    fun <T : CharSequence> bounded(names: Array<T>) = names.size
    fun <T> nested(names: Array<Array<String>>, item: T) = names.size to item
    fun <T> lists(names: MutableList<String>, item: T) = names.size to item
    fun <T> generic(names: MutableList<T>, item: T) = names.size to item
    fun <T> concreteDefaulted(count: Int = 0, names: Array<String>, item: T) = count + names.size to item
}

class ScopedArrays<T>(val names: Array<String>, val values: MutableList<String>, val item: T)

private fun attempt(block: () -> Any?): String {
    val result = runCatching(block)
    return result.fold({ it.toString() }, { it.javaClass.simpleName + "/" + it.cause?.javaClass?.simpleName })
}

fun compareJvmTypes() {
    val row = RecordEntry("key", listOf("item"))
    for ((unbound, bound) in listOf(RecordEntry::id to row::id, RecordEntry::values to row::values)) {
        val member = RecordEntry::class.members.single { it.name == unbound.name }
        println("case jvmRecord " + listOf(
            member.name, member == unbound, unbound == member, member.hashCode() == unbound.hashCode(),
            attempt { unbound.returnType == member.returnType }, attempt { bound.returnType == member.returnType },
            attempt { unbound.call(row) }, attempt { bound.call() }, attempt { member.call(row) },
        ))
    }
    val property = ShoppingCart::class.memberProperties.single { it.name == "items" }
        as KMutableProperty1<ShoppingCart, Any?>
    for (argument in listOf(emptyList<String>(), listOf("a"), mutableListOf("b"), null, "wrong")) {
        val target = ShoppingCart()
        println("case jvmSetter " + listOf(
            attempt { property.set(target, argument) }, target.items === argument, target.writes,
            attempt { property.setter.call(target, argument) }, target.items === argument, target.writes,
        ))
    }
    val arrays = ArraySignatures::class.declaredMemberFunctions.associateBy { it.name }
    val container = ScopedArrays::class.primaryConstructor!!.valueParameters
    fun first(name: String) = arrays.getValue(name).valueParameters.first().type
    println("case jvmArray " + listOf(
        first("concrete") == typeOf<Array<String>>(),
        first("nested") == typeOf<Array<Array<String>>>(),
        first("bounded").classifier == Array<CharSequence>::class,
        first("lists") == typeOf<MutableList<String>>(),
        first("lists") == typeOf<List<String>>(),
        first("generic").arguments.first().type?.classifier == arrays.getValue("generic").typeParameters.first(),
        container.first().type == typeOf<Array<String>>(),
        container[1].type == typeOf<MutableList<String>>(),
    ))
    val fn = arrays.getValue("concreteDefaulted")
    val keys = fn.parameters
    for (argument in listOf(arrayOf("test"), arrayOf(1), null)) {
        val target = ArraySignatures()
        println("case jvmArrayCall " + listOf(
            attempt { fn.call(target, 1, argument, "item") },
            attempt { fn.callBy(mapOf(keys[0] to target, keys[2] to argument, keys[3] to "item")) },
        ))
    }
}
