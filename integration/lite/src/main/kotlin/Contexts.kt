package lite

import kotlinx.reflect.lite.jvm.kotlin

class LiteContexts {
    context(who: String, n: Int)
    fun greet(left: String = who) = left + n

    context(who: String, n: Int)
    fun Double.greetExt(left: String = who) = toString() + left + n

    context(_: CharSequence)
    fun anonymous() = 0
}

fun compareLiteContexts() {
    compareLiteContextProperties()
    val subject = LiteContexts()
    val members = LiteContexts::class.java.kotlin.members.associateBy { it.name }
    for (name in listOf("greet", "greetExt", "anonymous")) {
        val member = members.getValue(name)
        println("lite context $name " + member.parameters.map { listOf(it.kind, it.index, it.name, it.isOptional) })
    }
    val member = members.getValue("greet")
    check(member.javaClass.name.startsWith("io.heapy.reflekt.lite.") == System.getProperty("expectIndexed").toBoolean()) {
        member.javaClass.name
    }
    val inputs = member.parameters
    fun failure(action: () -> Any?) = runCatching(action).exceptionOrNull()?.javaClass?.simpleName
    println("lite context calls " + listOf(
        member.call(subject, "who", 42, "ok"),
        failure { member.call(subject, "missing") },
        failure { member.callBy(mapOf(inputs.first() to subject)) },
        failure { member.callBy(mapOf(inputs.first() to subject, inputs.last() to "named")) },
    ))
}
