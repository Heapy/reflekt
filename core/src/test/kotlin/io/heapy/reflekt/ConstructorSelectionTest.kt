package io.heapy.reflekt

import io.heapy.reflekt.access.hasAccessGrant
import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.invocation.isOmitted
import io.heapy.reflekt.invocation.sharedFunctionReference
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.indexedAccessible
import io.heapy.reflekt.resolution.matchingConstructors
import io.heapy.reflekt.resolution.setIndexedAccessible
import io.heapy.reflekt.selection.ConstructorResolver
import kotlin.reflect.*
import kotlin.test.*

class ConstructorSelectionTest {
    class Owner(val id: Int) {
        constructor(text: String) : this(text.length)
        constructor() : this(0)
    }

    private class Defaults(val size: Int = 0, val text: String) {
        constructor(value: String = "default") : this(value.length, value)
        constructor(code: Byte = 1) : this(code.toInt(), "byte")
    }

    @Test fun singleAndAllOptionalConstructorsHaveIndependentSelectionRules() {
        val required: KFunction2<Int, String, Defaults> = ::Defaults
        val optional: KFunction1<String, Defaults> = ::Defaults
        val second: KFunction1<Byte, Defaults> = ::Defaults
        fun choices(count: Int) = ConstructorResolver(buildMetadata {
            add(required, typeOf<(Int, String) -> Defaults>(), FUNCTION_CONSTRUCTOR, emptyList()) { args ->
                Defaults(args[0] as Int, args[1] as String)
            }
            plainParameter("size", PARAMETER_VALUE or PARAMETER_OPTIONAL)
            plainParameter("text", PARAMETER_VALUE)
            if (count > 0) {
                add(optional, typeOf<(String) -> Defaults>(), FUNCTION_CONSTRUCTOR, emptyList()) {
                    if (isOmitted(it[0])) Defaults(value = "default") else Defaults(it[0] as String)
                }
                plainParameter("value", PARAMETER_VALUE or PARAMETER_OPTIONAL)
            }
            if (count > 1) {
                add(second, typeOf<(Byte) -> Defaults>(), FUNCTION_CONSTRUCTOR, emptyList()) { error("ambiguous") }
                plainParameter("code", PARAMETER_VALUE or PARAMETER_OPTIONAL)
            }
            complete(COMPLETE_CONSTRUCTORS)
        })
        val one = choices(0)
        assertNull(one.optionalConstructor())
        assertEquals(7, assertIs<Defaults>(assertNotNull(one.single).call(7, "given")).size)
        val two = choices(1)
        assertNull(two.single)
        val selected = assertNotNull(two.optionalConstructor())
        assertEquals("default", assertIs<Defaults>(selected.callBy(emptyMap())).text)
        assertEquals(3, assertIs<Defaults>(selected.call("abc")).size)
        assertNull(choices(2).optionalConstructor())
    }

    @Test fun cachedConstructorPlansNeverPublishAGrantWithTheSharedDeclaration() {
        val source = sharedFunctionReference(Owner::class, "<init>", "<init>()V", 0)
        val entry = TypeEntry(
            Owner::class, emptyList(), emptyList(), null, 0, { builder ->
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
            Owner::class, emptyList(), emptyList(), null, 0, null,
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
