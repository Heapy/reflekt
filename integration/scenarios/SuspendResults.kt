package cases.suspendresults

import kotlin.coroutines.*
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlin.reflect.KClass
import kotlin.reflect.KFunction
import kotlin.reflect.full.callSuspend
import kotlin.reflect.full.callSuspendBy
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.jvm.isAccessible

private var delayed = false
private var pending: (() -> Unit)? = null
private var trace = ""

private suspend fun number(): Int {
    trace += "enter;"
    if (!delayed) return 7
    return suspendCoroutine { continuation ->
        pending = { trace += "resume;"; continuation.resume(7) }
    }
}

@JvmInline value class Text(val text: String) {
    init { trace += "init;" }
}
@JvmInline value class Code(val value: Int)
@JvmInline value class Optional(val value: String?)
@JvmInline value class Box<T>(val value: T)

suspend fun topText(): Text = Text("top" + number())

open class Parent {
    open suspend fun inherited(prefix: String = "base"): Text = Text(prefix + number())
}

interface Source<T> {
    suspend fun load(): T
}

class Responses : Parent(), Source<Text> {
    override suspend fun load(): Text = Text("generic" + number())
    private suspend fun hidden(): Text = Text("private" + number())
    @JvmName("renamed") suspend fun named(): Text = Text("named" + number())
    override suspend fun inherited(prefix: String): Text = Text(prefix + "child" + number())
    suspend fun echo(prefix: Text = Text("default")): Text = Text(prefix.text + number())
    suspend fun primitive(): Code = Code(number())
    suspend fun generic(): Box<Int> = Box(number())
    suspend fun optional(): Optional = Optional(null).also { number() }
    suspend fun present(): Text? = Text("n" + number())
    suspend fun absent(): Text? { number(); return null }
    suspend fun failure(): Result<String> = Result.failure(IllegalStateException("failure" + number()))
    suspend fun throws(): Text = error("throw" + number())
}

private fun observe(label: String, block: suspend () -> Any?) {
    trace = ""
    var answer: Result<Any?>? = null
    block.startCoroutine(Continuation(EmptyCoroutineContext) { check(answer == null); answer = it })
    check((answer == null) == delayed && (pending != null) == delayed)
    pending?.let { pending = null; it() }
    val result = checkNotNull(answer).fold({ it }) { "${it.javaClass.name}/${it.cause?.javaClass?.name}" }
    // Pin the two immediate-result differences separately in compare.sh.
    val prefix = when {
        !delayed && label.startsWith("absent.") -> "F16"
        !delayed && label.startsWith("load.") -> "F17"
        else -> "case suspend-result"
    }
    println("$prefix $label $delayed $trace=$result")
}

fun compareSuspendResults(type: KClass<Responses>) {
    val owner = Responses()
    val members = type.memberFunctions.filter { it.isSuspend }.sortedBy { it.name }
    val parent: KFunction<*> = Source<Text>::load
    val targets: List<KFunction<*>> = members + ::topText + parent
    for (wait in listOf(false, true)) {
        delayed = wait
        for (fn in targets) {
            val name = if (fn === parent) "parent" else fn.name
            if (name == "hidden") fn.isAccessible = true
            val args = when (name) {
                "echo" -> arrayOf(owner, Text("arg"))
                "inherited" -> arrayOf(owner, "arg")
                "topText" -> emptyArray()
                else -> arrayOf(owner)
            }
            observe("$name.pos") { fn.callSuspend(*args) }
            observe("$name.map") { fn.callSuspendBy(fn.parameters.zip(args).toMap()) }
            observe("$name.raw") {
                suspendCoroutineUninterceptedOrReturn { completion -> fn.call(*args, completion) }
            }
            if (args.size == 2) observe("$name.default") {
                fn.callSuspendBy(mapOf(fn.parameters.first() to owner))
            }
        }
        observe("bound.default") { owner::echo.callSuspendBy(emptyMap()) }
    }
}
