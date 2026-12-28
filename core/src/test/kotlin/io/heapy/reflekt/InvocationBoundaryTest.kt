package io.heapy.reflekt

import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import java.lang.reflect.InvocationTargetException
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.reflect.*
import kotlin.test.*

class InvocationBoundaryTest {
    private class Gate {
        var calls = 0
        fun choose(enabled: Boolean, label: String): String {
            calls++
            return if (enabled) label else ""
        }
    }

    @Test fun aShortCallDefersErasureUntilTheGeneratedCastRejectsAnArgument() {
        var reads = 0
        val slot = object : KType by typeOf<Boolean>() {
            override val classifier: KClassifier get() {
                reads++
                return Boolean::class
            }
        }
        val method = buildMetadata {
            val arguments = listOf(typeOf<Gate>(), slot, typeOf<String>(), typeOf<String>())
            val signature = classType(Function3::class, false, false,
                *arguments.map(KTypeProjection::invariant).toTypedArray())
            add(Gate::choose, signature, FUNCTION_PUBLIC, emptyList()) { args ->
                (args[0] as Gate).choose(args[1] as Boolean, args[2] as String)
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("enabled", PARAMETER_VALUE)
            plainParameter("label", PARAMETER_VALUE)
        }.functions.getValue(Gate::choose)
        val owner = Gate()
        assertEquals("ok", method.call(owner, true, "ok"))
        assertEquals(0, reads)
        for (invalid in listOf(null, 1, "true")) {
            assertFailsWith<IllegalArgumentException> { method.call(owner, invalid, "bad") }
        }
        assertFailsWith<IllegalArgumentException> { method.call(owner, true, 1) }
        assertEquals(1, owner.calls)
    }

    private class Relay {
        val rejected = ClassCastException("body")
        fun accept(text: String): String = throw rejected
    }

    @Test fun anOpaqueClassifierDoesNotReplaceTheTargetsOwnException() {
        val opaque = object : KType by typeOf<String>() { override val classifier: KClassifier? = null }
        val signature = object : KType by typeOf<(Relay, String) -> String>() {
            override val arguments = listOf(typeOf<Relay>(), opaque, typeOf<String>()).map(KTypeProjection::invariant)
        }
        val relay = Relay()
        var calls = 0
        val target = buildMetadata {
            add(Relay::accept, signature, FUNCTION_PUBLIC, emptyList()) { args ->
                calls++
                (args[0] as Relay).accept(args[1] as String)
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("text", PARAMETER_VALUE)
        }.functions.getValue(Relay::accept)
        assertNull(target.parameters.last().erasedClass())
        val result = assertFailsWith<InvocationTargetException> { target.call(relay, "value") }
        assertSame(relay.rejected, result.cause)
        assertEquals(1, calls)
    }

    class Failing {
        companion object { init { error("class initialization") } }
    }

    @Test fun failedInitializationEscapesWhileAnIdenticalErrorFromAConstructorBodyIsWrapped() {
        // A failed JVM class stays erroneous. Give each invocation its own definition, including PIT replays.
        val parent = Failing::class.java
        val fresh = object : ClassLoader(parent.classLoader) {
            fun define(): Class<*> {
                val path = parent.name.replace('.', '/') + ".class"
                val code = checkNotNull(getResourceAsStream(path)).use { it.readBytes() }
                return defineClass(parent.name, code, 0, code.size)
            }
        }.define()
        fun constructor(type: Class<*>, create: () -> Any) = buildMetadata {
            val token = FunctionReferenceImpl(0, type, "<init>", "<init>()V", 0)
            add(token, typeOf<() -> Any>(), FUNCTION_CONSTRUCTOR, emptyList()) { create() }
        }.functions.values.single()

        val broken = constructor(fresh) { fresh.getConstructor().newInstance() }
        val initial = assertFailsWith<ExceptionInInitializerError> { broken.call() }
        assertEquals("class initialization", initial.cause?.message)
        assertFailsWith<NoClassDefFoundError> { broken.callBy(emptyMap()) }

        val user = ExceptionInInitializerError("constructor body")
        val healthy = constructor(Relay::class.java) { throw user }
        assertSame(user, assertFailsWith<InvocationTargetException> { healthy.call() }.cause)
    }
}
