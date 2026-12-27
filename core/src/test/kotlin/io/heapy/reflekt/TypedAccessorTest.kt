package io.heapy.reflekt

import io.heapy.reflekt.access.expose
import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.*
import kotlin.jvm.internal.MutablePropertyReference1Impl
import kotlin.reflect.KMutableProperty1
import kotlin.reflect.typeOf
import kotlin.test.*

class TypedAccessorTest {
    private class Owner(var text: String)

    private fun MetadataBuilder.registerProperty() {
        val flags = FUNCTION_PRIVATE or FUNCTION_GETTER_METHOD or FUNCTION_SETTER_METHOD
        addPlain(Owner::text, flags, typeOf<String>(), typeOf<Owner>(), null) { (it[0] as Owner).text }
        plainParameter(null, PARAMETER_INSTANCE)
        addPlain(Owner::text, flags or FUNCTION_SETTER, typeOf<Unit>(), typeOf<Owner>(), typeOf<String>()) {
            (it[0] as Owner).text = it[1] as String
            Unit
        }
        plainParameter(null, PARAMETER_INSTANCE)
        plainParameter("text", PARAMETER_VALUE)
    }

    @Test fun equalUnboundReferencesDoNotShareTheGrantOfTheirDeclaration() {
        val index = Lookup(listOf(object : ReflektIndex {
            override fun formatVersion() = IndexFormat.VERSION
            override fun register(sink: IndexSink) {
                sink.addType(Owner::class, "", "", null, 0, null) { it.registerProperty() }
            }
        }))
        fun reference() = MutablePropertyReference1Impl(Owner::class.java, "text", "getText()Ljava/lang/String;", 0)
        val first = reference()
        val second = reference()
        assertEquals(first, second)
        assertNotSame(first, second)
        val read = assertNotNull(index.resolveCallable(first))
        val write = assertNotNull(index.resolveCallable(first, setter = true))
        val owner = Owner("first")
        assertFailsWith<IllegalAccessException> { read.call(owner) }
        setIndexedAccessible(read, true)
        try {
            assertSame(Unit, write.call(owner, "second"))
            assertEquals("second", assertNotNull(index.resolveCallable(first)).call(owner))
            val denied = assertNotNull(index.resolveCallable(second))
            assertFailsWith<IllegalAccessException> { denied.call(owner) }
        } finally {
            setIndexedAccessible(read, false)
        }
        assertFailsWith<IllegalAccessException> { write.call(owner, "third") }
        assertEquals("second", owner.text)
    }

    @Test fun lookupKeepsTheReadTypeAndIndependentUnitWriter() {
        val table = buildMetadata { registerProperty() }
        val property = assertIs<KMutableProperty1<*, *>>(table.expose(Owner::text))
        val read = indexedGetter1(property)
        val write = indexedSetter1(property)
        val owner = Owner("first")
        assertEquals(typeOf<String>(), read.returnType)
        assertEquals(typeOf<Unit>(), write.returnType)
        assertFailsWith<IllegalAccessException> { read.call(owner) }
        setIndexedAccessible(read, true)
        assertEquals("first", indexedCallable(property).call(owner))
        assertFailsWith<IllegalAccessException> { write.call(owner, "blocked") }
        assertEquals("first", read.call(owner))
        setIndexedAccessible(write, true)
        assertSame(Unit, write.call(owner, "second"))
        assertEquals("second", read.call(owner))
        setIndexedAccessible(read, false)
        assertFailsWith<IllegalAccessException> { read.call(owner) }
        assertSame(Unit, indexedSetter(property).call(owner, "third"))
        assertEquals("third", owner.text)
    }
}
