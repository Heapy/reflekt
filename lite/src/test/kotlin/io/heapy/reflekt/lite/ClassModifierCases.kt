package io.heapy.reflekt.lite

import io.heapy.reflekt.Reflekt
import io.heapy.reflekt.ReflektClass
import io.heapy.reflekt.index.IndexSink
import io.heapy.reflekt.index.indexedEntry
import io.heapy.reflekt.model.*
import io.heapy.reflekt.model.ClassOperation.*
import io.heapy.reflekt.runtime.indexedClassFlag
import io.heapy.reflekt.runtime.indexedClassValue
import kotlin.reflect.KClass
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.reflect.lite.KClass as LiteClass

// Deliberately use ordinary classes and one wire bit per entry. Native reflection and aliased bits must fail.
internal object ClassModifierCases {
    private class Data
    private class Inner
    private class Value
    private class Companion
    private class Open
    private class Final
    private class Sealed
    private class Abstract
    private class Fun

    private class Case(
        val type: KClass<*>,
        val mask: Int,
        val operation: ClassOperation,
        val dsl: (ReflektClass<*>) -> Boolean,
        val lite: (LiteClass<*>) -> Boolean,
    )

    private val cases = listOf(
        Case(Data::class, CLASS_DATA, IS_DATA, { it.isData }, { it.isData }),
        Case(Inner::class, CLASS_INNER, IS_INNER, { it.isInner }, { it.isInner }),
        Case(Value::class, CLASS_VALUE, IS_VALUE, { it.isValue }, { it.isValue }),
        Case(Companion::class, CLASS_COMPANION, IS_COMPANION, { it.isCompanion }, { it.isCompanion }),
        Case(Open::class, CLASS_OPEN, IS_OPEN, { it.isOpen }, { it.isOpen }),
        Case(Final::class, CLASS_FINAL, IS_FINAL, { it.isFinal }, { it.isFinal }),
        Case(Sealed::class, CLASS_SEALED, IS_SEALED, { it.isSealed }, { it.isSealed }),
        Case(Abstract::class, CLASS_ABSTRACT, IS_ABSTRACT, { it.isAbstract }, { it.isAbstract }),
        Case(Fun::class, CLASS_FUN, IS_FUN, { it.isFun }, { it.isFun }),
    )

    fun register(sink: IndexSink) {
        for (case in cases) {
            sink.addType(case.type, "", "kotlin.Any", null, CLASS_CONCRETE or case.mask, {
                error("Loaded constructors for ${case.type}")
            }) { error("Loaded members for ${case.type}") }
        }
    }

    fun verify() {
        assertEquals(ClassOperation.entries.filter { it.modifier != 0 }.toSet(), cases.map { it.operation }.toSet())
        val classes: Map<KClass<*>, ReflektClass<*>> = Reflekt.classes().withSuperType<Any>().toList().associateBy { it.kClass }
        for (case in cases) {
            val entry = checkNotNull(indexedEntry(case.type))
            val dsl = classes.getValue(case.type)
            val lite = liteClass(case.type.java)
            for (query in cases) {
                val expected = case === query
                val label = "${case.type} ${query.operation}"
                assertEquals(expected, indexedClassFlag(case.type, query.mask), "generated $label")
                assertEquals(expected, indexedClassValue(case.type, query.operation), "runtime $label")
                assertEquals(expected, entry.has(query.operation), "core $label")
                assertEquals(expected, query.dsl(dsl), "DSL $label")
                assertEquals(expected, query.lite(lite), "Lite $label")
            }
            assertFailsWith<IllegalArgumentException> { entry.has(MEMBERS) }
        }
    }
}
