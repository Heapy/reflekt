package io.heapy.reflekt

import io.heapy.reflekt.index.Catalog
import io.heapy.reflekt.index.FunctionEntry
import kotlin.reflect.*
import kotlin.reflect.full.*
import kotlin.test.*

class ReflectionTest {
    data class User(val name: String, val age: Int = 42, val alias: String? = "guest")
    class Ambiguous {
        constructor(number: Int)
        constructor(name: String)
    }

    @Test fun constructorAndMemberMetadataLoadIndependentlyOnce() {
        val loaded = mutableListOf<String>()
        val index = Catalog {
            addType(User::class, "", "", null, ClassModifiers.CONCRETE,
                constructors = { loaded += "constructors" }, details = { loaded += "members" })
            addType(Ambiguous::class, "", "", null, ClassModifiers.CONCRETE, constructors = null, details = {})
        }
        val user = index.types.getValue(User::class)
        assertTrue(loaded.isEmpty())
        assertSame(user.constructorDetails, user.constructorDetails)
        assertEquals(listOf("constructors"), loaded)
        assertSame(user.details, user.details)
        assertEquals(listOf("constructors", "members"), loaded)

        val shared = index.types.getValue(Ambiguous::class)
        assertSame(shared.details, shared.constructorDetails)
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

    @Test fun typeMatchingIsContravariantInInputsAndCovariantInOutput() {
        fun stringify(value: Number): String = value.toString()
        val entry = FunctionEntry(::stringify, emptyList(), typeOf<(Number) -> String>())
        assertTrue(entry.matches(typeOf<(Int) -> CharSequence?>()))
        assertFalse(entry.matches(typeOf<(Int?) -> String>()))
        assertFalse(entry.matches(typeOf<(Any) -> String>()))
        assertFalse(entry.matches(typeOf<() -> String>()))
    }
}
