package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.IndexSink
import io.heapy.reflekt.index.Lookup
import io.heapy.reflekt.index.ReflektIndex
import io.heapy.reflekt.invocation.SharedFunction
import io.heapy.reflekt.invocation.sharedFunction
import io.heapy.reflekt.invocation.sharedProperty
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.ParameterModifiers
import io.heapy.reflekt.resolution.indexedCallable
import io.heapy.reflekt.resolution.resolveCallable
import kotlin.reflect.typeOf
import kotlin.test.*

class SharedReferencesTest {
    class Empty
    class Item(val number: Int) {
        fun plus(delta: Int) = number + delta
    }

    @Test fun anEqualHandleAndAnIndependentLookupDoNotAcquireTheCanonicalTarget() {
        fun reference() = sharedFunction(Item::class, "plus", "plus(I)I", Item::plus) as SharedFunction
        val indexHandle = reference()
        val equivalent = reference()
        fun index(result: Int) = Lookup(listOf(object : ReflektIndex {
            override fun formatVersion() = IndexFormat.VERSION
            override fun register(sink: IndexSink) {
                sink.addType(Item::class, "", "", null, 0, null) { builder ->
                    builder.add(indexHandle, typeOf<(Item, Int) -> Int>(), 0, emptyList()) { result }
                }
            }
        }))
        assertEquals(indexHandle, equivalent)
        val first = index(1)
        val second = index(2)
        assertSame(first.resolveCallable(indexHandle), first.resolveCallable(equivalent))
        assertNotSame(first.resolveCallable(indexHandle), second.resolveCallable(indexHandle))
        assertNull(indexHandle.canonical)
        assertNull(equivalent.canonical)
        val target = buildMetadata {
            add(indexHandle, typeOf<(Item, Int) -> Int>(), 0, emptyList()) { 42 }
        }.functions.getValue(indexHandle)
        equivalent.link(target)
        assertNull(equivalent.canonical)
        indexHandle.link(target)
        assertSame(target, indexHandle.canonical)
        assertSame(target, indexedCallable(indexHandle))
    }

    @Test fun anOrdinaryInvokerCanReuseTheTypedBody() {
        val zero = sharedFunction(Empty::class, "<init>", "<init>()V", ::Empty)
        val one = sharedFunction(Item::class, "<init>", "<init>(I)V", ::Item)
        val two = sharedFunction(Item::class, "plus", "plus(I)I", Item::plus)
        val read = sharedProperty(Item::class, "number", "getNumber()I", Item::number)
        val functions = buildMetadata {
            addShared(zero, 0, typeOf<Empty>(), null, null)
            addShared(one, 0, typeOf<Item>(), typeOf<Int>(), null)
            plainParameter("number", ParameterModifiers.VALUE)
            addShared(two, 0, typeOf<Int>(), typeOf<Item>(), typeOf<Int>())
            plainParameter(null, ParameterModifiers.INSTANCE)
            plainParameter("delta", ParameterModifiers.VALUE)
            addShared(read, 0, typeOf<Int>(), typeOf<Item>(), null)
            plainParameter(null, ParameterModifiers.INSTANCE)
        }.functions
        assertIs<Empty>(functions.getValue(zero).call())
        val item = assertIs<Item>(functions.getValue(one).call(42))
        val method = functions.getValue(two)
        assertEquals(51, method.call(item, 9))
        assertEquals(47, method.callBy(mapOf(method.parameters[0] to item, method.parameters[1] to 5)))
        assertEquals(42, functions.getValue(read).call(item))
        assertFailsWith<IllegalArgumentException> { method.call(item) }
        assertFailsWith<IllegalArgumentException> { method.callBy(emptyMap()) }
        assertFailsWith<IllegalArgumentException> {
            buildMetadata { addShared(Item::plus, 0, typeOf<Int>(), typeOf<Item>(), typeOf<Int>()) }
        }
    }

    @Suppress("UNCHECKED_CAST")
    @Test fun sharingPreservesIdentityAndTypedInvocation() {
        val zero = sharedFunction(Empty::class, "<init>", "<init>()V", ::Empty)
        val one = sharedFunction(Item::class, "<init>", "<init>(I)V", ::Item)
        val two = sharedFunction(Item::class, "plus", "plus(I)I", Item::plus)
        val read = sharedProperty(Item::class, "number", "getNumber()I", Item::number)
        for ((origin, handle) in listOf(::Empty to zero, ::Item to one, Item::plus to two, Item::number to read)) {
            assertEquals(origin, handle)
            assertEquals(handle, origin)
            assertEquals(origin.hashCode(), handle.hashCode())
        }
        assertIs<Empty>((zero as () -> Empty)())
        val item = (one as (Int) -> Item)(5)
        assertEquals(12, (two as (Item, Int) -> Int)(item, 7))
        assertEquals(5, (read as (Item) -> Int)(item))
        assertFailsWith<ClassCastException> { (two as (String, Int) -> Int)("wrong", 0) }
    }
}
