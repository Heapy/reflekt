package lite

import kotlinx.reflect.lite.*
import kotlinx.reflect.lite.full.isAccessible as granted
import kotlinx.reflect.lite.jvm.kotlin as asLite

fun compareLiteContextAccess() {
    val subject = LitePropertyContexts()
    val type = LitePropertyContexts::class.java.asLite
    for (name in listOf("secret", "privateExtension")) {
        fun lookup() = type.members.single { it.name == name } as KMutableProperty<*>
        val p = lookup()
        val g = p.getter
        val s = p.setter
        val alias = g.property as KMutableProperty<*>
        val read = s.property.getter
        val write = alias.setter
        val args = if (name == "secret") arrayOf(subject, 7) else arrayOf(subject, 7, "ext")
        fun flags(member: KMutableProperty<*>) =
            listOf(member, member.getter, member.setter).joinToString("") { if (it.granted) "1" else "0" }
        fun keys(fn: KCallable<*>) = fn.parameters.associateWith {
            when (it.kind) {
                KParameter.Kind.INSTANCE -> subject
                KParameter.Kind.EXTENSION_RECEIVER -> "ext"
                KParameter.Kind.VALUE -> "set"
            }
        }
        val propertyKeys = keys(p)
        val getterKeys = keys(g)
        val setterKeys = keys(s)
        fun outcome(block: () -> Any?) = runCatching(block).fold({ it }, { it.javaClass.simpleName })
        fun snapshot() = listOf(
            flags(p), flags(alias), g.granted, s.granted, outcome { alias.call(*args) },
            outcome { read.call(*args) }, outcome { write.call(*args, "set") }, subject.last,
            outcome { alias.callBy(propertyKeys) }, outcome { read.callBy(getterKeys) },
            outcome { write.callBy(setterKeys) }, subject.last,
        )
        val states = buildList {
            add(snapshot())
            g.granted = true
            add(snapshot())
            write.granted = true
            add(snapshot())
            val other = lookup()
            println("context-access independent $name " + listOf(
                flags(other), outcome { other.getter.call(*args) != null }, outcome { other.setter.call(*args, "set") },
            ))
            read.granted = false
            add(snapshot())
            alias.granted = true
            add(snapshot())
            p.granted = false
            add(snapshot())
        }
        println("lite context-access $name " + listOf(
            g.property === p, s.property === p, g == read, s == write, g == s,
            g.hashCode() == read.hashCode(), s.hashCode() == write.hashCode(), states,
        ))
    }
}
