package lite

import kotlinx.reflect.lite.*
import kotlinx.reflect.lite.jvm.kotlin

class LitePropertyContexts {
    var last = "-"
    val String.normalExtension get() = length

    context(key: String, n: Int)
    val many get() = key + n

    context(code: Int)
    var selected: String
        get() = last + code
        set(value) { last = value + code }

    context(_: CharSequence, code: Int)
    var String.decorated: String
        get() = this + code
        set(value) { last = this + value + code }
}

fun compareLiteContextProperties() {
    val subject = LitePropertyContexts()
    val members = LitePropertyContexts::class.java.kotlin.members.associateBy { it.name }
    fun outcome(block: () -> Any?) = runCatching(block).fold({ it }, { it.javaClass.simpleName })
    fun slots(member: KCallable<*>) = member.parameters.map { listOf(it.kind, it.index, it.name) }
    for (name in listOf("many", "selected", "decorated", "normalExtension")) {
        val member = members.getValue(name) as KProperty<*>
        val args = when (name) {
            "normalExtension" -> arrayOf(subject, "ext")
            "selected" -> arrayOf(subject, 11)
            "decorated" -> arrayOf(subject, "key", 11, "ext")
            else -> arrayOf(subject, "key", 11)
        }
        val visible = member.parameters.associateWith { if (it.index == 0) subject else "ext" }
        println("lite context-property $name " + listOf(
            member is KMutableProperty<*>, member is KProperty1<*, *>, member is KProperty2<*, *, *>,
            slots(member), outcome { member.call(*args) }, outcome { member.callBy(visible) },
            outcome { (member as? KProperty1<Any?, *>)?.get(subject) },
            outcome { (member as? KProperty2<Any?, Any?, *>)?.get(subject, "ext") },
            member.getter.name, slots(member.getter), outcome { member.getter.call(*args) },
        ))
        if (member is KMutableProperty<*>) {
            val writer = member.setter
            println("lite context-property write-$name " + listOf(
                writer.name, slots(writer), outcome { writer.call(*args, "next") }, subject.last,
            ))
        }
        check(member.javaClass.name.startsWith("io.heapy.reflekt.lite.") == System.getProperty("expectIndexed").toBoolean()) {
            member.javaClass.name
        }
    }
}
