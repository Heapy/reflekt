package io.heapy.reflekt

import io.heapy.reflekt.invocation.ParameterMetadata
import io.heapy.reflekt.invocation.erasedClass
import io.heapy.reflekt.invocation.isOmitted
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import java.lang.reflect.InvocationTargetException
import kotlin.reflect.*
import kotlin.test.*

class ExactPrimitiveArgumentsTest {
    private class Flag {
        var calls = 0
        val failure = IllegalArgumentException("rejected by target")
        fun read(enabled: Boolean): Boolean {
            calls++
            if (!enabled) throw failure
            return true
        }
    }

    @Test fun directPrimitiveCastFailuresAndTargetExceptionsCrossDifferentBoundaries() {
        val fn = buildMetadata {
            addPlain(Flag::read, 0, typeOf<Boolean>(), typeOf<Flag>(), typeOf<Boolean>()) {
                (it[0] as Flag).read(it[1] as Boolean)
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("enabled", PARAMETER_VALUE)
        }.functions.getValue(Flag::read)
        val flag = Flag()
        for (invalid in listOf(null, "true", 1)) {
            assertFailsWith<IllegalArgumentException> { fn.call(flag, invalid) }
            assertFailsWith<IllegalArgumentException> {
                fn.callBy(mapOf(fn.parameters[0] to flag, fn.parameters[1] to invalid))
            }
        }
        assertEquals(0, flag.calls)
        assertSame(flag.failure, assertFailsWith<InvocationTargetException> { fn.call(flag, false) }.cause)
        assertEquals(true, fn.call(flag, true))
        assertEquals(2, flag.calls)
    }

    private class Target {
        var defaults = 0
        fun decode(version: Int = ++defaults, enabled: Boolean, tag: Char, size: Byte) =
            listOf(version, enabled, tag, size)
    }

    @Test fun nonWideningSlotsAreValidatedBeforeTheEarlierDefaultRuns() {
        val target = Target()
        var calls = 0
        val fn = buildMetadata {
            add(Target::decode, typeOf<(Target, Int, Boolean, Char, Byte) -> List<Any>>(), 0, emptyList()) { args ->
                calls++
                check(isOmitted(args[1]))
                (args[0] as Target).decode(enabled = args[2] as Boolean, tag = args[3] as Char, size = args[4] as Byte)
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("version", PARAMETER_VALUE or PARAMETER_OPTIONAL)
            for (name in listOf("enabled", "tag", "size")) plainParameter(name, PARAMETER_VALUE)
        }.functions.getValue(Target::decode)
        val p = fn.parameters
        val valid = mapOf(p[0] to target, p[2] to false, p[3] to Char.MAX_VALUE, p[4] to Byte.MIN_VALUE)
        for ((slot, invalid) in listOf(2 to 0, 3 to 65, 4 to 1.toShort())) {
            for (value in listOf(invalid, null)) {
                assertFailsWith<IllegalArgumentException> { fn.callBy(valid + (p[slot] to value)) }
                assertEquals(0, calls)
                assertEquals(0, target.defaults)
            }
        }
        assertEquals(listOf(1, false, Char.MAX_VALUE, Byte.MIN_VALUE), fn.callBy(valid))
        assertEquals(1, calls)
        assertEquals(1, target.defaults)
    }

    private fun slot(type: KType): KParameter = ParameterMetadata(
        0, "input", type, PARAMETER_VALUE, emptyList(), Target::decode, false,
    )

    @Test fun erasureFollowsTheWholeChainIncludingBoxedBoundsAndMissingMetadata() {
        buildMetadata {
            declare(Target::class, "T", KVariance.INVARIANT)
            declare(Target::class, "U", KVariance.INVARIANT)
            declare(Target::class, "V", KVariance.INVARIANT)
            bounds(0, parameterType(1, false))
            bounds(1, typeOf<Int?>())
            bounds(2)
            assertSame(Int::class.javaObjectType, slot(parameterType(0, false)).erasedClass())
            assertSame(Int::class.javaObjectType, slot(definiteParameterType(1)).erasedClass())
            assertNull(slot(parameterType(2, false)).erasedClass())
        }
        assertSame(Int::class.javaPrimitiveType, slot(typeOf<Int>()).erasedClass())
    }
}
