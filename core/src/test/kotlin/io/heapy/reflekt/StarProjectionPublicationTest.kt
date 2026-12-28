package io.heapy.reflekt

import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.types.projectType
import kotlin.jvm.internal.Reflection
import kotlin.reflect.KType
import kotlin.reflect.KTypeProjection
import kotlin.reflect.typeOf
import kotlin.test.*

class StarProjectionPublicationTest {
    private fun attemptWrite(type: KType, index: Int) {
        val arguments = type.arguments as? MutableList<KTypeProjection> ?: return
        try {
            arguments[index] = KTypeProjection.invariant(typeOf<Int>())
        } catch (_: UnsupportedOperationException) {
            // A read-only view can reject the write.
        }
    }

    private fun assertFrozen(expected: KType, installed: KType) {
        val hash = installed.hashCode()
        attemptWrite(installed, 0)
        assertEquals(expected, installed)
        assertEquals(installed, expected)
        assertEquals(hash, installed.hashCode())
        assertEquals(expected.hashCode(), hash)
    }

    @Test fun generatedStarLiteralsAreIsolatedFromBothTheirSourceAndReaders() {
        val source = typeOf<Pair<*, *>>()
        val metadata = buildMetadata { starProjectedType(source) }
        attemptWrite(source, 1)
        val published = assertNotNull(metadata.starProjectedType)
        assertFrozen(typeOf<Pair<*, *>>(), published)
        assertSame(published, metadata.starProjectedType)
    }

    @Test fun copyingArgumentsDoesNotNarrowPlatformTypes() {
        val platform = Reflection.platformType(typeOf<Pair<*, *>>(), typeOf<Pair<*, *>?>())
        val installed = buildMetadata { starProjectedType(platform) }.starProjectedType
        assertEquals(platform, installed)
        assertEquals(installed, platform)
    }

    @Test fun exposedStarArgumentsCannotRewriteAPublishedType() {
        for (nullable in listOf(false, true)) {
            val star = KTypeProjection.STAR
            val metadata = buildMetadata {
                starProjectedType(classType(Pair::class, nullable, false, star, star))
            }
            val expected = if (nullable) typeOf<Pair<*, *>?>() else typeOf<Pair<*, *>>()
            assertFrozen(expected, assertNotNull(metadata.starProjectedType))
        }
    }

    @Test fun theTypeFactoryFreezesStarsAndRetainsNullabilityAndMutability() {
        val star = KTypeProjection.STAR
        assertFrozen(typeOf<Triple<*, *, *>>(), projectType(Triple::class, listOf(star, star, star), false))
        assertFrozen(typeOf<List<*>?>(), projectType(List::class, listOf(star), true))
        val mutable = buildMetadata { starProjectedType(typeOf<MutableMap<*, *>>()) }
        assertFrozen(typeOf<MutableMap<*, *>>(), assertNotNull(mutable.starProjectedType))
        assertNotEquals(typeOf<Map<*, *>>(), mutable.starProjectedType)
    }
}
