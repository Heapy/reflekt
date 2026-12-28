package io.heapy.reflekt

import io.heapy.reflekt.access.readMember
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import kotlin.jvm.internal.PropertyReference0Impl
import kotlin.reflect.*
import kotlin.test.*

private enum class Palette { RED, BLUE }

private val <T> List<T>.front: T get() = first()

class IndexedGetterTest {
    @Test fun anEnumEntryGetterChangesVisibilityOnlyOnTheDiscoveredReference() {
        fun reference() = PropertyReference0Impl(Palette::class.java, "entries", "getEntries()Lkotlin/enums/EnumEntries;", 0)
        val discovered = reference()
        for (internal in listOf(false, true)) {
            val table = buildMetadata {
                val flags = FUNCTION_STATIC or if (internal) FUNCTION_INTERNAL_GETTER else 0
                addPlain(discovered, flags, typeOf<List<Palette>>(), null, null) { Palette.entries }
            }
            val row = table.functions.getValue(discovered)
            val actual = readMember(discovered, row)
            val literal = reference()
            assertEquals(discovered, literal)
            assertNotSame(discovered, literal)
            assertEquals(KVisibility.PUBLIC, row.visibility)
            assertEquals(if (internal) KVisibility.INTERNAL else KVisibility.PUBLIC, actual.visibility)
            assertEquals(KVisibility.PUBLIC, readMember(literal, row).visibility)
            assertEquals(Palette.entries, actual.call())
        }
    }

    @Test fun aGenericExtensionGetterRetainsItsOwnTypeParameterAndReceiver() {
        val key = List<String>::front
        val table = buildMetadata {
            declare(key, "T", KVariance.INVARIANT)
            bounds(0, typeOf<Any?>())
            val slot = parameterType(0, false)
            val receiver = classType(List::class, false, false, KTypeProjection.invariant(slot))
            addPlain(key, FUNCTION_EXTENSION, slot, receiver, null) { (it[0] as List<*>).first() }
            plainParameter(null, PARAMETER_EXTENSION)
        }
        val row = table.functions.getValue(key)
        val getter = readMember(key, row)
        val parameter = getter.typeParameters.single()
        assertSame(row.typeParameters.single(), parameter)
        assertSame(parameter, getter.returnType.classifier)
        assertSame(parameter, getter.parameters.single().type.arguments.single().type!!.classifier)
        assertEquals("item", getter.call(listOf("item")))
    }
}
