package io.heapy.reflekt

import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.types.*
import java.lang.constant.Constable
import java.lang.constant.ConstantDesc
import java.lang.invoke.MethodType
import kotlin.reflect.*
import kotlin.test.*

class TypeBoundaryTest {
    private open class Foreign<T>
    private class Child<T> : Foreign<T>()

    @Test fun invariantArgumentsRequireBothDirectionsEvenWhenOneCannotBeResolved() {
        val star = typeOf<Array<Foreign<*>>>()
        val exact = typeOf<Array<Foreign<String>>>()
        val child = typeOf<Array<Child<String>>>()
        // The foreign generic declaration has no variance or substituted supertypes in this index.
        assertNull(resolveSubtype(typeOf<Child<String>>(), typeOf<Foreign<String>>()))
        assertEquals(false, resolveSubtype(typeOf<Foreign<String>>(), typeOf<Child<String>>()))
        assertEquals(false, resolveSubtype(child, exact))
        assertEquals(false, resolveSubtype(exact, child))
        assertNull(resolveSubtype(star, exact))
        assertNull(resolveSubtype(exact, star))
        assertNull(resolveSubtype(typeOf<Array<Foreign<String>>>(), typeOf<Array<Foreign<CharSequence>>>()))
    }

    @Test fun opaqueClassifiersCannotBeRecoveredFromTheOtherSideOfABound() {
        val unknown = object : KType by typeOf<String>() { override val classifier: KClassifier? = null }
        assertNull(resolveSubtype(unknown, typeOf<Any>()))
        assertNull(resolveSubtype(typeOf<String>(), unknown))
        val parameter = buildMetadata {
            declare(Foreign::class, "T", KVariance.INVARIANT)
            bounds(0, typeOf<Number>())
        }.typeParameters!!.single()
        val value = projectType(parameter, emptyList(), nullable = false)
        val optional = projectType(parameter, emptyList(), nullable = true)
        assertEquals(true, resolveSubtype(value, optional))
        assertEquals(false, resolveSubtype(optional, value))
    }

    private enum class Explicit : Constable {
        ITEM { override fun label() = name };
        abstract fun label(): String
    }

    private enum class Implicit {
        ITEM { override fun label() = name };
        abstract fun label(): String
    }

    @Test fun mappedStringsAndNumbersDoNotAcquireTheConstantApiOfTheirJvmWrappers() {
        for (parent in listOf(Constable::class, ConstantDesc::class)) {
            assertFalse(isKotlinSubclass(String::class, parent))
            assertFalse(isKotlinSubclass(Int::class, parent))
            assertFalse(isKotlinSubclass(Long::class, parent))
        }
        assertTrue(isKotlinSubclass(MethodType::class, Constable::class))
    }

    @Test fun entrySubclassesPickUpExplicitButNotMappedInterfacesFromTheirEnum() {
        val custom = Explicit.ITEM.javaClass.kotlin
        val plain = Implicit.ITEM.javaClass.kotlin
        assertNotEquals<KClass<*>>(Explicit::class, custom)
        assertNotEquals<KClass<*>>(Implicit::class, plain)
        assertTrue(isKotlinSubclass(custom, Constable::class))
        assertFalse(isKotlinSubclass(plain, Constable::class))
    }

    @Test fun anAnyOnlyClassEdgeNeedsNoSeparateTransitiveOrGenericTable() {
        val root = buildMetadata { superclasses(listOf(Any::class)) }
        assertNull(root.allSupertypes)
        assertEquals(listOf(Any::class), root.allSuperclasses)
        val incomplete = buildMetadata { superclasses(listOf(Foreign::class)) }
        assertNull(incomplete.allSuperclasses)
    }

    @Test fun compiledClassClosureIsUsedOnlyWhenNoTypedClosureCanBeRead() {
        val names = listOf(Foreign::class, Any::class)
        val legacy = buildMetadata { allSuperclasses(names) }
        assertEquals(names, legacy.allSuperclasses)
        val current = buildMetadata {
            allSuperclasses(names)
            allSupertypes(listOf(listOf(typeOf<CharSequence>(), typeOf<Any>())))
        }
        assertEquals(listOf(CharSequence::class, Any::class), current.allSuperclasses)
    }
}
