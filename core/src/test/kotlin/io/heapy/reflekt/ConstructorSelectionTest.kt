package io.heapy.reflekt

import io.heapy.reflekt.access.hasAccessGrant
import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.invocation.sharedFunctionReference
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.indexedAccessible
import io.heapy.reflekt.resolution.matchingConstructors
import io.heapy.reflekt.resolution.setIndexedAccessible
import kotlin.reflect.*
import kotlin.test.*

class ConstructorSelectionTest {
    class Owner(val id: Int) {
        constructor(text: String) : this(text.length)
        constructor() : this(0)
    }

    @Test fun onlyPublicConstructorsCanBeReusedWithoutAnAccessView() {
        for (access in listOf(FUNCTION_PUBLIC, FUNCTION_INTERNAL, FUNCTION_PROTECTED, FUNCTION_PRIVATE)) {
            val source = sharedFunctionReference(Owner::class, "<init>", "<init>()V", 0)
            val entry = TypeEntry(
                Owner::class, emptyList(), emptyList(), null, ClassModifiers(0), { builder ->
                    builder.addPlain(source, FUNCTION_CONSTRUCTOR or FUNCTION_FINAL or access, typeOf<Owner>(), null, null) { Owner() }
                    builder.complete(COMPLETE_CONSTRUCTORS)
                },
            ) { error("constructor query requested members") }
            val first = assertIs<List<*>>(entry.constructors.all()).single()
            if (access == FUNCTION_PUBLIC) {
                assertSame(source, first)
                assertSame(source, entry.constructors.single?.reference)
            } else {
                assertNull(entry.constructors.single)
                assertTrue(hasAccessGrant(assertIs<KFunction<*>>(first)))
                assertNotSame(first, assertIs<List<*>>(entry.constructors.all()).single())
            }
        }
    }

    @Test fun cachedConstructorPlansNeverPublishAGrantWithTheSharedDeclaration() {
        val source = sharedFunctionReference(Owner::class, "<init>", "<init>()V", 0)
        val entry = TypeEntry(
            Owner::class, emptyList(), emptyList(), null, ClassModifiers(0), { builder ->
                builder.addPlain(source, FUNCTION_CONSTRUCTOR or FUNCTION_PRIVATE, typeOf<Owner>(), null, null) { Owner() }
                builder.complete(COMPLETE_CONSTRUCTORS)
            },
        ) { error("constructor query requested members") }
        fun handle() = assertIs<KFunction<*>>(assertIs<List<*>>(entry.constructors.all()).single())
        val first = handle()
        assertTrue(hasAccessGrant(first))
        assertFailsWith<IllegalAccessException> { first.call() }
        setIndexedAccessible(first, true)
        assertIs<Owner>(first.call())
        val second = handle()
        assertNotSame(first, second)
        assertFalse(hasAccessGrant(source))
        assertTrue(hasAccessGrant(second))
        assertFalse(indexedAccessible(second))
        assertFailsWith<IllegalAccessException> { second.call() }
    }

    @Test fun matchingUsesOnlyPublicConstructorsInRegistrationOrder() {
        val number: KFunction1<Int, Owner> = ::Owner
        val text: KFunction1<String, Owner> = ::Owner
        val hidden: KFunction0<Owner> = ::Owner
        fun table(complete: Boolean) = TypeEntry(
            Owner::class, emptyList(), emptyList(), null, ClassModifiers(0), null,
        ) { builder ->
            builder.add(text, typeOf<(String) -> Owner>(), FUNCTION_CONSTRUCTOR, null) { error("invoked") }
            builder.add(hidden, typeOf<() -> Owner>(), FUNCTION_CONSTRUCTOR or FUNCTION_PRIVATE, null) { error("invoked") }
            builder.add(Owner::id, typeOf<(Owner) -> Int>(), FUNCTION_PUBLIC, null) { error("read") }
            builder.add(number, typeOf<(Int) -> Owner>(), FUNCTION_CONSTRUCTOR, null) { error("invoked") }
            if (complete) builder.complete(COMPLETE_CONSTRUCTORS)
        }
        assertNull(table(false).matchingConstructors { _, _ -> error("incomplete") })
        val calls = mutableListOf<KFunction<*>>()
        val entry = table(true)
        val selected = entry.matchingConstructors { fn, signature ->
            calls.add(fn)
            signature == typeOf<(Int) -> Owner>()
        }
        assertEquals(listOf<KFunction<*>>(text, number), calls)
        assertSame(number, assertNotNull(selected).single())
        calls.clear()
        val failure = IllegalStateException()
        val observed = assertFailsWith<IllegalStateException> {
            entry.matchingConstructors { fn, _ ->
                calls.add(fn)
                throw failure
            }
        }
        assertSame(failure, observed)
        assertEquals(listOf<KFunction<*>>(text), calls)
    }
}
