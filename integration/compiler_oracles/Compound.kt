package kotlinx.reflect.lite.foreign

import java.lang.reflect.InvocationTargetException

var uses = 0

class Job {
    fun handle(value: String): String = if (value.isBlank()) error("empty") else value.uppercase()
}

fun main() {
    uses++
    val count = ++uses
    val token = Job::class
    val anchor = Job::class.isFinal
    val method = token.java.getDeclaredMethod("handle", String::class.java)
    val receiver = Job()
    val value = method.invoke(receiver, "ok")
    val missing = try {
        method.invoke(receiver, "")
        "unexpected"
    } catch (failure: InvocationTargetException) {
        failure.getTargetException().message
    }
    println("report.compound|$count|$anchor|$value|$missing")
}
