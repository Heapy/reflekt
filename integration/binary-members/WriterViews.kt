package frozen

import kotlin.reflect.*
import kotlin.reflect.jvm.isAccessible
import shared.Mark
import shared.WriterParent

open class WriterChild : WriterParent()
class WriterRelay : WriterChild()

private fun KAnnotatedElement.labels() = annotations.filterIsInstance<Mark>().map { it.value }

private inline fun denied(write: () -> Unit) {
    val failure = checkNotNull(runCatching(write).exceptionOrNull())
    if (failure is IllegalAccessException) return
    check(failure.javaClass.name == "kotlin.reflect.full.IllegalCallableAccessException" &&
        failure.cause is IllegalAccessException) { failure }
}

fun main() {
    for (receiver in listOf(WriterParent(), WriterChild(), WriterRelay())) {
        val property = receiver::class.members.single { it.name == "status" } as KMutableProperty<*>
        val writer = property.setter
        val (instance, input) = writer.parameters
        val field = property.labels() == listOf("field")
        val expected = if (field) "named" else "NAMED"
        denied { writer.call(receiver, "before") }
        check(receiver.status == "initial")
        writer.isAccessible = true
        try {
            writer.call(receiver, "direct")
            check(receiver.status == if (field) "direct" else "DIRECT")
            writer.callBy(mapOf(input to "named", instance to receiver))
        } finally {
            writer.isAccessible = false
        }
        denied { writer.callBy(mapOf(instance to receiver, input to "after")) }
        check(receiver.status == expected)
        // Full 2.5 cannot read annotations from a missing method. FieldSlots pins that case.
        val argument = if (field) emptyList() else input.labels()
        println("writer.views|" + listOf(receiver::class.simpleName, property.labels(), property.getter.labels(),
            writer.visibility, writer.labels(), input.name, argument, receiver.status))
    }
}
