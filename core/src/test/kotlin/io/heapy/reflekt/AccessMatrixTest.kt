package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.*
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.*
import kotlin.test.*

private class Slot : ReadWriteProperty<Owner, String> {
    var getters = 0
    var fields = 0
    var content = "original"
    override fun getValue(thisRef: Owner, property: KProperty<*>): String {
        getters++
        return content
    }
    override fun setValue(thisRef: Owner, property: KProperty<*>, value: String) { content = value }
}

private class Owner {
    val storage = Slot()
    var value by storage
    val plain = "plain"
    companion object
}

/** Register real property references so direct and enumerated lookups use the same declaration. */
class AccessMatrixProvider : ReflektIndex {
    override fun formatVersion() = IndexFormat.VERSION

    override fun register(sink: IndexSink) {
        sink.addType(Owner.Companion::class, "", "", { Owner.Companion }, CLASS_COMPANION or CLASS_OBJECT, null) {
            it.plainClass(Owner.Companion::class)
        }
        sink.addType(Owner::class, "", "", null, CLASS_FINAL, null) { builder ->
            builder.companionObject(Owner.Companion::class)
            builder.add(Owner::value, typeOf<(Owner) -> String>(), FUNCTION_ACCESS_MASK, emptyList()) { args ->
                (args[0] as Owner).value
            }
            builder.parameter(null, PARAMETER_INSTANCE, emptyList())
            builder.delegate { args -> (args[0] as Owner).storage.also { it.fields++ } }
            builder.add(Owner::value, typeOf<(Owner, String) -> Unit>(), FUNCTION_SETTER, emptyList()) { args ->
                (args[0] as Owner).value = args[1] as String
            }
            builder.parameter(null, PARAMETER_INSTANCE, emptyList())
            builder.parameter("value", PARAMETER_VALUE, emptyList())
            builder.add(Owner::plain, typeOf<(Owner) -> String>(), FUNCTION_GETTER_METHOD, emptyList()) { args ->
                (args[0] as Owner).plain
            }
            builder.parameter(null, PARAMETER_INSTANCE, emptyList())
            builder.complete(COMPLETE_PROPERTIES)
        }
    }
}

class AccessMatrixTest {
    @Test fun directAndProjectedPropertyGrantsAreIndependent() {
        val metadata = assertNotNull(indexedEntry(Owner::class))
        val properties = assertIs<List<*>>(metadata.resolve(ClassOperation.MEMBER_PROPERTIES))
        val projected = assertIs<KMutableProperty1<Any?, Any?>>(properties.single { (it as KCallable<*>).name == "value" })
        val first = Owner::value
        val second = Owner::value
        val owner = Owner()
        assertNotSame(first, second)
        assertEquals(first, second)
        assertFalse(indexedAccessible(first))
        assertFailsWith<IllegalAccessException> { indexedDelegate(first, owner) }
        assertFailsWith<IllegalAccessException> { projected.getDelegate(owner) }
        assertEquals(0, owner.storage.fields)

        val getter = indexedGetter1(first)
        val setter = indexedSetter1(first)
        setIndexedAccessible(getter, true)
        try {
            assertTrue(indexedAccessible(getter))
            assertFalse(indexedAccessible(setter))
            assertFalse(indexedAccessible(first))
            assertSame(owner.storage, indexedDelegate(first, owner))
            assertEquals(0, owner.storage.getters)
            assertFailsWith<IllegalAccessException> { indexedDelegate(second, owner) }
            assertFailsWith<IllegalAccessException> { indexedDelegate(projected, owner) }
            setIndexedAccessible(setter, true)
            assertTrue(indexedAccessible(first))
            setter(owner, "changed")
            assertEquals("changed", getter(owner))
            assertEquals(1, owner.storage.getters)
            setIndexedAccessible(getter, false)
            assertFalse(indexedAccessible(first))
            assertFalse(indexedAccessible(setter))
            assertFailsWith<IllegalAccessException> { indexedDelegate(first, owner) }
        } finally {
            setIndexedAccessible(first, false)
        }
        setIndexedAccessible(projected, true)
        assertSame(owner.storage, projected.getDelegate(owner))
        assertFailsWith<IllegalAccessException> { indexedDelegate(first, owner) }
        assertEquals(2, owner.storage.fields)
        assertEquals(1, owner.storage.getters)
    }

    @Test fun missingReceiverPrecedesAccessButForeignReceiverFollowsIt() {
        val property = assertIs<KProperty1<Any?, *>>(Owner::value)
        val plain = assertIs<KProperty1<Any?, *>>(Owner::plain)
        assertNull(indexedDelegate(plain, Owner()))
        assertNull(indexedDelegate(plain, null))
        assertFailsWith<NullPointerException> { indexedDelegate(property, null) }
        assertFailsWith<IllegalAccessException> { indexedDelegate(property, "foreign") }
        setIndexedAccessible(property, true)
        try {
            assertFailsWith<NullPointerException> { indexedDelegate(property, null) }
            assertFailsWith<IllegalArgumentException> { indexedDelegate(property, "foreign") }
        } finally {
            setIndexedAccessible(property, false)
        }
    }

    @Test fun companionResolutionFollowsTheInstalledIndex() {
        val owner = assertNotNull(indexedEntry(Owner::class))
        assertEquals(Owner.Companion::class, owner.resolve(ClassOperation.COMPANION_OBJECT))
        assertSame(Owner.Companion, owner.resolve(ClassOperation.COMPANION_OBJECT_INSTANCE))
    }
}
