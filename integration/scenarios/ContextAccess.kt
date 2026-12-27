@file:OptIn(ExperimentalContextParameters::class)

package cases

import kotlin.reflect.*
import kotlin.reflect.jvm.isAccessible as granted

fun compareContextAccess(type: KClass<PropertyContexts>) {
    val subject = PropertyContexts()
    for (name in listOf("secret", "privateExtension")) {
        fun lookup() = type.members.single { it.name == name } as KMutableProperty<*>
        val p = lookup()
        val g = p.getter
        val s = p.setter
        val alias = g.property as KMutableProperty<*>
        val read = s.property.getter
        val write = alias.setter
        fun flags(member: KMutableProperty<*>) =
            listOf(member, member.getter, member.setter).joinToString("") { if (it.granted) "1" else "0" }
        fun keys(fn: KCallable<*>) = fn.parameters.associateWith {
            when (it.kind) {
                KParameter.Kind.INSTANCE -> subject
                KParameter.Kind.CONTEXT -> 7
                KParameter.Kind.EXTENSION_RECEIVER -> "ext"
                KParameter.Kind.VALUE -> "set"
            }
        }
        val propertyKeys = keys(p)
        val getterKeys = keys(g)
        val setterKeys = keys(s)
        val denied = mutableSetOf<String>()
        fun outcome(block: () -> Any?) = runCatching(block).fold({ it }) {
            if (it is IllegalAccessException || it.cause is IllegalAccessException) {
                denied.add(it.javaClass.simpleName)
                "denied"
            } else it.javaClass.simpleName
        }
        fun snapshot() = listOf(
            flags(p), flags(alias), g.granted, s.granted, outcome { alias.callBy(propertyKeys) },
            outcome { read.callBy(getterKeys) }, outcome { write.callBy(setterKeys) }, subject.description,
        )
        val states = buildList {
            add(snapshot())
            g.granted = true
            add(snapshot())
            write.granted = true
            add(snapshot())
            val other = lookup()
            println("context-access independent $name " + listOf(
                flags(other), outcome { other.getter.callBy(getterKeys) != null }, outcome { other.setter.callBy(setterKeys) },
            ))
            read.granted = false
            add(snapshot())
            alias.granted = true
            add(snapshot())
            p.granted = false
            add(snapshot())
        }
        println("context-access denied $name $denied")
        println("case context-access $name " + listOf(
            g.property === p, s.property === p, g == read, s == write, g == s,
            g.hashCode() == read.hashCode(), s.hashCode() == write.hashCode(), states,
        ))
    }
}
