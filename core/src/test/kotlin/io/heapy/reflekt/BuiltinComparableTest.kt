package io.heapy.reflekt

import io.heapy.reflekt.types.projectType
import io.heapy.reflekt.types.resolveSubtype
import kotlin.reflect.KType
import kotlin.reflect.KTypeProjection
import kotlin.reflect.typeOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BuiltinComparableTest {
    @Test fun primitiveAndStringDeclarationsInheritComparableOfTheirOwnType() {
        val mapped = listOf(
            typeOf<Byte>(), typeOf<Short>(), typeOf<Int>(), typeOf<Long>(), typeOf<Float>(), typeOf<Double>(),
            typeOf<Boolean>(), typeOf<Char>(), typeOf<String>(),
        )
        for (argument in mapped) {
            val parent = projectType(Comparable::class, listOf(KTypeProjection.invariant(argument)), nullable = false)
            for (source in mapped) {
                assertEquals(source == argument, resolveSubtype(source, parent), "$source <: $parent")
            }
        }
    }

    @Test fun nullabilityBelongsToTheSupertypeAndNotToTheSelfArgument() {
        assertEquals(true, resolveSubtype(typeOf<Int?>(), typeOf<Comparable<Int>?>()))
        assertEquals(false, resolveSubtype(typeOf<Int?>(), typeOf<Comparable<Int>>()))
        assertEquals(false, resolveSubtype(typeOf<Int>(), typeOf<Comparable<Int?>>()))
        assertEquals(false, resolveSubtype(typeOf<String?>(), typeOf<Comparable<String?>?>()))
        assertEquals(true, resolveSubtype(typeOf<String?>(), typeOf<Comparable<String>?>()))
    }

    @Test fun theInheritedArgumentUsesTheNormalContravariantRules() {
        assertEquals(false, resolveSubtype(typeOf<Int>(), typeOf<Comparable<Number>>()))
        assertEquals(false, resolveSubtype(typeOf<String>(), typeOf<Comparable<CharSequence>>()))
        assertEquals(true, resolveSubtype(typeOf<String>(), typeOf<Comparable<Nothing>>()))
        assertEquals(false, resolveSubtype(typeOf<String>(), typeOf<Comparable<Nothing?>>()))
        assertEquals(true, resolveSubtype(typeOf<Long>(), typeOf<Comparable<*>>()))
        val lower = projectType(Comparable::class, listOf(KTypeProjection.contravariant(typeOf<Long>())), false)
        assertEquals(true, resolveSubtype(typeOf<Long>(), lower))
        assertEquals(false, resolveSubtype(typeOf<Byte>(), lower))
    }

    @Test fun anInconsistentForeignTypeCannotUseTheMappedDeclaration() {
        val malformed = object : KType by typeOf<Int>() {
            override val arguments = listOf(KTypeProjection.STAR)
        }
        assertNull(resolveSubtype(malformed, typeOf<Comparable<Int>>()))
    }

    private class ByNumber : Comparable<Number> {
        override fun compareTo(other: Number): Int = 0
    }

    @Test fun aForeignComparableMayUseAnUnrelatedArgument() {
        val foreign = typeOf<ByNumber>()
        assertEquals(true, resolveSubtype(foreign, typeOf<Comparable<*>>()))
        assertNull(resolveSubtype(foreign, typeOf<Comparable<Number>>()))
        assertNull(resolveSubtype(foreign, typeOf<Comparable<ByNumber>>()))
        assertEquals(false, resolveSubtype(typeOf<Number>(), typeOf<Comparable<*>>()))
    }
}
