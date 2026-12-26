package minimal.suspended

import minimal.Item
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.reflect.full.primaryConstructor

suspend fun main() {
    val result = suspendCoroutine<Int> { continuation ->
        Thread { continuation.resume(Item::class.primaryConstructor!!.callBy(emptyMap()).id) }.start()
    }
    check(result == 7)
    println("Suspend main OK")
}
