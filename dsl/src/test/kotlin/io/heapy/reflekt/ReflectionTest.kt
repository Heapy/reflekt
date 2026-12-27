package io.heapy.reflekt

import kotlin.reflect.*
import kotlin.reflect.full.*
import kotlin.test.*

class ReflectionTest {
    data class User(val name: String, val age: Int = 42, val alias: String? = "guest")
    class Ambiguous {
        constructor(number: Int)
        constructor(name: String)
    }

    @Test fun namesPreserveNullAndDefaults() {
        val user = Reflekt.createInstance<User>(mapOf("name" to "Ada", "alias" to null))
        assertEquals(User("Ada", alias = null), user)
        assertFailsWith<IllegalArgumentException> { Reflekt.createInstance<User>(mapOf("typo" to "Ada")) }
        assertFailsWith<IllegalArgumentException> { Reflekt.createInstance<User>(emptyMap()) }
    }

    @Test fun resolverCanDeferToDefault() {
        val user = Reflekt.createInstance<User> { if (it.name == "name") "Jo" else Reflekt.UseDefault }
        assertEquals(User("Jo"), user)
        assertFailsWith<IllegalArgumentException> { Reflekt.createInstance<Ambiguous>(emptyMap()) }
    }

    @Test fun dynamicKClassAndCallableOperations() {
        val type: KClass<User> = Reflekt.classOf<User>()
        val user = type.primaryConstructor!!.callByName(mapOf("name" to "Jo"))
        val copy = user::copy
        assertEquals(User("Jo", 17), copy.callByName(mapOf("age" to 17)))
        assertEquals("Jo", type.memberProperties.single { it.name == "name" }.get(user))
        assertEquals("Jo", type.memberFunctions.single { it.name == "component1" }.call(user))
    }

    @Test fun constructorOverloads() {
        val factory = Reflekt.constructor<Ambiguous, (Int) -> Ambiguous>()
        assertIs<Ambiguous>(factory(1))
        assertFailsWith<IllegalArgumentException> { Reflekt.constructor<Ambiguous, (Boolean) -> Ambiguous>() }
    }

    @Test fun wildcardAcceptsEitherOverloadButDoesNotResolveAmbiguity() {
        val expected = typeOf<Function1<*, Ambiguous>>()
        assertTrue(Ambiguous::class.constructors.all { it.matches(expected) })
        assertFailsWith<IllegalArgumentException> { Reflekt.constructor<Ambiguous, Function1<*, Ambiguous>>() }
        assertFalse(Ambiguous::class.constructors.any { it.matches(typeOf<Function1<*, String>>()) })
    }

    @Test fun wildcardsStillRequireMatchingArity() {
        assertTrue(typeOf<(Int) -> String>().matchesSignature(typeOf<Function1<*, *>>()))
        assertFalse(typeOf<(Int) -> String>().matchesSignature(typeOf<Function0<*>>()))
    }

    @Test fun bottomTypesUseKotlinSubtyping() {
        assertTrue(typeOf<() -> Nothing>().matchesSignature(typeOf<() -> String>()))
        assertTrue(typeOf<() -> Nothing?>().matchesSignature(typeOf<() -> String?>()))
        assertFalse(typeOf<() -> Nothing?>().matchesSignature(typeOf<() -> String>()))
    }

    interface Maker<in I, out R> : (I) -> R

    @Test fun fullFallbackRejectsCustomFunctionSubtypesBeforeCasting() {
        val ctor = Ambiguous::class.constructors.single { it.parameters.single().type.classifier == Int::class }
        assertTrue(ctor.matches(typeOf<(Int) -> Ambiguous>()))
        assertFalse(ctor.matches(typeOf<Maker<Int, Ambiguous>>()))
        assertFailsWith<IllegalArgumentException> { Reflekt.constructor<Ambiguous, Maker<Int, Ambiguous>>() }
    }

    @Test fun typeMatchingIsContravariantInInputsAndCovariantInOutput() {
        val signature = typeOf<(Number) -> String>()
        assertTrue(signature.matchesSignature(typeOf<(Int) -> CharSequence?>()))
        assertFalse(signature.matchesSignature(typeOf<(Int?) -> String>()))
        assertFalse(signature.matchesSignature(typeOf<(Any) -> String>()))
        assertFalse(signature.matchesSignature(typeOf<() -> String>()))
    }
}
