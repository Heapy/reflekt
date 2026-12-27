package lite

import kotlinx.reflect.lite.*
import kotlinx.reflect.lite.full.*
import kotlinx.reflect.lite.jvm.kotlin

private suspend fun assertDenied(call: suspend () -> Any?) {
    val failure = runCatching { call() }.exceptionOrNull()
    check(failure is IllegalAccessException || failure?.cause is IllegalAccessException) { "Expected denied accessor, got $failure" }
}

suspend fun compareSuspendAccessors() {
    val subject = LitePropertyContexts()
    val members = LitePropertyContexts::class.java.kotlin.members
    for (name in listOf("selected", "secret")) {
        val property = members.single { it.name == name } as KMutableProperty<*>
        val read = property.getter
        val write = property.setter
        val key = 7
        if (name == "secret") {
            assertDenied { read.callSuspend(subject, key) }
            assertDenied { write.callSuspend(subject, key, "denied") }
        }
        property.isAccessible = true
        val a = write.callSuspend(subject, key, "first")
        val b = read.callSuspend(subject, key)
        println("lite suspended-accessor $name " + listOf(a, b))
        property.isAccessible = false
        if (name == "secret") {
            assertDenied { read.callSuspend(subject, key) }
        }
    }
}
