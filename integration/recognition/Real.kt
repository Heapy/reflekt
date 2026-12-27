package probe

import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

class Subject {
    @JvmField var field = "field"
    fun value() = "value"
    fun fail(): Nothing = error("failed")
}

fun inspect(method: Method, receiver: Subject) {
    check(method.canAccess(receiver))
    check(method.trySetAccessible())
    method.isAccessible = true
    method.setAccessible(false)
    check(method.name == "value")
    check(method.getName() == "value")
    check(method.invoke(receiver) == "value")
}

fun main() {
    val type = Subject::class.java
    check(Class.forName("probe.Subject") === type)
    val receiver = type.getDeclaredConstructor().newInstance()
    inspect(type.getDeclaredMethod("value"), receiver)
    val field = type.getDeclaredField("field")
    check(field.get(receiver) == "field")
    field.set(receiver, "written")
    check(receiver.field == "written")
    val failure = runCatching { type.getDeclaredMethod("fail").invoke(receiver) }.exceptionOrNull()
    check(failure is InvocationTargetException && failure.targetException.message == "failed")
    // This method comes from the actual Lite JAR and has no registered operation.
    val projection = kotlinx.reflect.lite.KTypeProjection(null, null)
    check(projection.copy() == projection)
    check(kotlinx.reflect.lite.foreign.external() == listOf("signal", "custom", "inherited", "overload1"))
    println("reflection checked")
}
