import kotlin.reflect.KFunction
import kotlin.reflect.full.callSuspend
import kotlin.reflect.full.callSuspendBy

@JvmInline value class Token(val text: String)

interface Source<T> {
    suspend fun load(): T
}

class Concrete : Source<Token> {
    override suspend fun load(): Token = Token("ok")
}

suspend fun main() {
    val target = Concrete()
    val function: KFunction<*> = Concrete::load
    val parent: KFunction<*> = Source<Token>::load
    println(target.load())
    println(parent.callSuspend(target))
    println(parent.callSuspendBy(mapOf(parent.parameters.single() to target)))
    println(runCatching { function.callSuspend(target) })
    println(runCatching { function.callSuspendBy(mapOf(function.parameters.single() to target)) })
}
