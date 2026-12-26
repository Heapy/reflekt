package cases

import kotlin.reflect.*
import kotlin.reflect.jvm.isAccessible

class AccessorProbe {
    val readOnly = 80
    var editable = 10
    private var secret = 20
    var partially = 30
        private set
    private var custom = 40
        get() = field + 1
        set(value) { field = value + 1 }
    var derived: Int
        get() = editable + 1
        set(value) { editable = value + 1 }
    @JvmField var exposed = 60
    private fun hidden() = secret
    fun visible() = editable
}

private fun accessFlags(property: KMutableProperty1<*, *>): String =
    listOf(property, property.getter, property.setter).joinToString("") { if (it.isAccessible) "1" else "0" }

fun compareAccessorHandles(type: KClass<AccessorProbe>) {
    val sample = AccessorProbe()
    for (name in listOf("editable", "secret", "partially", "custom", "derived", "exposed")) {
        val p = type.members.first { it.name == name } as KMutableProperty1<*, *>
        val g = p.getter
        val s = p.setter
        val states = mutableListOf<Any?>(accessFlags(p))
        g.isAccessible = true
        states += accessFlags(p)
        states += runCatching { g.call(sample) }.getOrNull()
        states += runCatching { s.call(sample, 70) }.isSuccess
        s.isAccessible = true
        states += accessFlags(p)
        states += runCatching { s.call(sample, 77) }.isSuccess
        states += runCatching { g.call(sample) }.getOrNull()
        g.isAccessible = false
        states += accessFlags(p)
        states += runCatching { s.call(sample, 71) }.isSuccess
        g.isAccessible = true
        states += accessFlags(p)
        p.isAccessible = false
        states += accessFlags(p)
        s.isAccessible = true
        states += accessFlags(p)
        p.isAccessible = true
        states += accessFlags(p)
        p.isAccessible = false
        println("case access $name $states")
    }
    val read = type.members.first { it.name == "readOnly" } as KProperty1<*, *>
    read.getter.isAccessible = true
    println("case readOnly " + listOf(read.isAccessible, read.getter.isAccessible))
    read.getter.isAccessible = false
    val bound = sample::editable
    bound.getter.isAccessible = true
    println("case bound access " + listOf(bound.isAccessible, bound.getter.isAccessible, bound.setter.isAccessible))
    bound.isAccessible = false
    val visible = type.members.first { it.name == "visible" }
    visible.isAccessible = true
    println("case shared " + listOf(visible.isAccessible, type.members.first { it.name == "visible" }.isAccessible,
        type.members.single { it.name == "visible" }.isAccessible))
    visible.isAccessible = false
}
