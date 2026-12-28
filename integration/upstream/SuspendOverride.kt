import kotlin.reflect.full.callSuspend
import kotlin.reflect.full.callSuspendBy

@JvmInline value class Token(val text: String)
@JvmInline value class Payload(val data: Any)

interface Source<T> {
    suspend fun load(): T
}

class Concrete : Source<Token> {
    override suspend fun load(): Token = Token("ok")
}

class Boxed : Source<Payload> {
    override suspend fun load(): Payload = Payload("bridge")
}

private suspend fun <T> compare(target: Source<T>, direct: T) {
    val parent = Source::class.members.single { it.name == "load" }
    val function = target::class.members.single { it.name == "load" }
    println(direct)
    println(parent.callSuspend(target))
    println(parent.callSuspendBy(mapOf(parent.parameters.single() to target)))
    println(runCatching { function.callSuspend(target) })
    println(runCatching { function.callSuspendBy(mapOf(function.parameters.single() to target)) })
}

suspend fun main() {
    val text = Concrete()
    compare(text, text.load())
    val payload = Boxed()
    compare(payload, payload.load())
}
