import kotlin.reflect.KType
import kotlin.reflect.KTypeProjection
import kotlin.reflect.full.createType
import kotlin.reflect.typeOf

fun main() {
    val external = object : KType by typeOf<String>() {}
    val built = runCatching { List::class.createType(listOf(KTypeProjection.invariant(external))) }
    println(built.fold({ "created ${it.arguments.size}" }, { "rejected $it" }))
    built.onSuccess {
        val x = typeOf<List<Any>>()
        println("native ${typeOf<List<String>>() == x}")
        println(runCatching { it == x }.fold(Any::toString, { reason -> reason.stackTraceToString() }))
    }
}
