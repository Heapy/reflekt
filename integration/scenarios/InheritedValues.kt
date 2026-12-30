package cases.valueslots

import kotlin.reflect.full.callSuspendBy
import kotlin.reflect.full.memberFunctions

open class ValueStore<T> {
    var calls = 0
    var saved: T? = null
    fun erased(): Any? = saved
    fun echo(value: T): T {
        calls++
        saved = value
        return value
    }

    fun wide(a: Int = 1, b: Int = 2, c: Int = 3, d: Int = 4, value: T): T {
        calls += a + b + c + d
        saved = value
        return value
    }

    suspend fun later(a: Int = 1, b: Int = 2, c: Int = 3, d: Int = 4, value: T): T =
        wide(a, b, c, d, value)
}

class CodeStore : ValueStore<Id>()
class OptionalCodeStore : ValueStore<Id?>()
class NameStore : ValueStore<Label>()
class OptionalNameStore : ValueStore<Label?>()
class TokenStore : ValueStore<Token>()
class NestedStore : ValueStore<Nested>()
class GenericStore : ValueStore<Generic<String>>()

private fun ValueStore<*>.method() = this::class.memberFunctions.single { it.name == "echo" }

@Suppress("UNCHECKED_CAST")
suspend fun compareInheritedValues() {
    for ((owner, good) in listOf(
        CodeStore() to Id(2), OptionalCodeStore() to Id(2), NameStore() to Label("text"),
        TokenStore() to Token(null), NestedStore() to Nested(Id(2)), GenericStore() to Generic("key"),
    )) {
        val fn = owner.method()
        val typed = fn as Function2<Any?, Any?, *>
        for ((index, arg) in listOf(good, null, 2, "text").withIndex()) {
            fun observe(mode: String, action: () -> Any?) {
                owner.calls = 0
                val result = try { action() } catch (failure: Throwable) {
                    "${failure.javaClass.simpleName}(${failure.cause?.javaClass?.simpleName})"
                }
                println("case projected-value ${owner::class.simpleName} $index $mode $result ${owner.calls}")
            }
            observe("call") { fn.call(owner, arg) }
            observe("by") { fn.callBy(fn.parameters.zip(listOf(owner, arg)).toMap()) }
            observe("typed") { typed(owner, arg) }
        }
    }

    val codes = CodeStore()
    val wide = CodeStore::class.memberFunctions.single { it.name == "wide" }
    for (arg in listOf(Id(8), null, 2)) {
        codes.calls = 0
        val result = try {
            wide.callBy(mapOf(wide.parameters.first() to codes, wide.parameters.last() to arg))
        } catch (failure: Throwable) {
            "${failure.javaClass.simpleName}(${failure.cause?.javaClass?.simpleName})"
        }
        println("case projected-default $arg $result ${codes.calls}")
    }

    // The returned value alone cannot show whether the erased body stored an Int in a T = Id slot.
    codes.method().call(codes, Id(7))
    val read = try { codes.saved!!.value.toString() } catch (failure: ClassCastException) {
        failure.javaClass.simpleName
    }
    val names = OptionalNameStore()
    val missing = names.method().call(names, null)
    val stored = codes.erased()?.javaClass?.simpleName
    val later = CodeStore::class.memberFunctions.single { it.name == "later" }
    codes.calls = 0
    val result = later.callSuspendBy(mapOf(later.parameters.first() to codes, later.parameters.last() to null))
    println("projected-storage $stored $read ${missing?.javaClass?.simpleName} $result ${codes.calls}")
}
