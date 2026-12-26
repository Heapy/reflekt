package io.heapy.reflekt

import kotlin.test.*

class SharedReferencesTest {
    class Empty
    class Item(val number: Int) {
        fun plus(delta: Int) = number + delta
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
