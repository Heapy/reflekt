package cases

import kotlin.reflect.*
import kotlin.reflect.full.*
import kotlin.reflect.jvm.isAccessible

private suspend fun assertDenied(call: suspend () -> Any?) {
    val failure = runCatching { call() }.exceptionOrNull()
    check(failure is IllegalAccessException || failure?.cause is IllegalAccessException) { "Expected denied accessor, got $failure" }
}

suspend fun compareSuspendAccessors() {
    val subject = PropertyContexts()
    val members = PropertyContexts::class.members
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
        val receiver = listOf(subject, key)
        val a = write.callSuspend(subject, key, "first")
        val b = read.callSuspendBy(read.parameters.zip(receiver).toMap())
        val c = write.callSuspendBy(write.parameters.zip(receiver + "second").toMap())
        val d = read.callSuspend(subject, key)
        println("case suspended-accessor $name " + listOf(a, b, c, d))
        property.isAccessible = false
        if (name == "secret") {
            assertDenied { read.callSuspendBy(read.parameters.zip(receiver).toMap()) }
        }
    }
}
