package io.heapy.reflekt

import io.heapy.reflekt.access.AccessGrant
import io.heapy.reflekt.access.expose
import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.setIndexedAccessible
import java.lang.reflect.InaccessibleObjectException
import java.lang.reflect.InvocationTargetException
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.reflect.*
import kotlin.test.*

private fun leading(prefix: String = "!", times: Int) = prefix.repeat(times)
private fun zero() = 0
private fun <T : CharSequence> echoSequence(value: T) = value

class InvocationContractTest {
    private open class Text
    @Test fun inheritedAnyMethodSeparatesReceiverChecksFromTargetFailures() {
        val fn = buildMetadata {
            addAnyMethod(Text::class, "toString", FUNCTION_OPEN or FUNCTION_PUBLIC)
        }.functions.values.single()
        val failure = IllegalStateException("entered target")
        assertEquals("value", fn.call(object : Text() { override fun toString() = "value" }))
        assertFailsWith<NullPointerException> { fn.call(null) }
        val error = assertFailsWith<InvocationTargetException> {
            fn.call(object : Text() { override fun toString(): String = throw failure })
        }
        assertSame(failure, error.cause)
    }

    @Test fun leadingDefaultValidatesTheNextSlotEvenWithoutAReceiver() {
        var calls = 0
        val fn = buildMetadata {
            add(::leading, typeOf<(String, Int) -> String>(), FUNCTION_STATIC, emptyList()) { args ->
                calls++
                if (isOmitted(args[0])) leading(times = args[1] as Int)
                else leading(args[0] as String, args[1] as Int)
            }
            plainParameter("prefix", PARAMETER_VALUE or PARAMETER_OPTIONAL)
            plainParameter("times", PARAMETER_VALUE)
        }.functions.getValue(::leading)
        val times = fn.parameters.last()
        assertFailsWith<IllegalArgumentException> { fn.callBy(mapOf(times to 2L)) }
        assertEquals(0, calls)
        assertEquals("!!", fn.callBy(mapOf(times to 2)))
        assertEquals(1, calls)
    }

    @Test fun primitiveSlotErrorsDoNotBecomeTargetExceptions() {
        var calls = 0
        val fn = buildMetadata {
            add(::leading, typeOf<(String, Int) -> String>(), FUNCTION_STATIC, emptyList()) { args ->
                val prefix = args[0] as String
                val count = intArgument(args[1])
                calls++
                leading(prefix, count)
            }
            plainParameter("prefix", PARAMETER_VALUE)
            plainParameter("times", PARAMETER_VALUE)
        }.functions.getValue(::leading)
        assertFailsWith<IllegalArgumentException> { fn.call("x", 2L) }
        assertFailsWith<IllegalArgumentException> { fn.call("x", null) }
        assertEquals(0, calls)
        assertEquals("xx", fn.call("x", 2.toByte()))
        assertEquals(1, calls)
    }

    @Test fun privateNullaryFunctionHasNoImplicitReceiverToValidate() {
        val fn = buildMetadata {
            add(::zero, typeOf<() -> Int>(), FUNCTION_PRIVATE, emptyList()) { zero() }
        }.expose(::zero)
        assertFailsWith<IllegalAccessException> { fn.call() }
        setIndexedAccessible(fn, true)
        assertEquals(0, fn.call())
        assertEquals(0, fn.callBy(emptyMap()))
    }

    @Test fun interfaceOnlyBoundsUseTheFirstInterfaceForErasure() {
        val original: KFunction1<String, String> = ::echoSequence
        val fn = buildMetadata {
            declare(original, "T", KVariance.INVARIANT)
            bounds(0, typeOf<CharSequence>())
            val type = parameterType(0, false)
            addPlain(original, FUNCTION_PUBLIC, type, type, null) { echoSequence(it[0] as CharSequence) }
            plainParameter("value", PARAMETER_VALUE)
        }.functions.getValue(original)
        assertEquals("T", fn.typeParameters.single().name)
        assertSame(fn.typeParameters.single(), fn.returnType.classifier)
        assertEquals(CharSequence::class.java, fn.parameters.single().erasedClass())
        assertEquals("abc", fn.call("abc"))
        assertFailsWith<IllegalArgumentException> { fn.call(123) }
    }

    private annotation class Marker(val id: String)

    @Test fun callableFlagsAreIndependentAndForeignReferencesHaveNoJvmContainer() {
        val flags = listOf(FUNCTION_FINAL, FUNCTION_OPEN, FUNCTION_ABSTRACT, FUNCTION_INLINE,
            FUNCTION_OPERATOR, FUNCTION_INFIX, FUNCTION_EXTERNAL)
        val reference = object : KFunction<Int> by ::zero {
            override val annotations = listOf(Marker("original"))
        }
        for (flag in flags) {
            val fn = buildMetadata {
                add(reference, typeOf<() -> Int>(), flag, null) { zero() }
            }.functions.getValue(reference)
            assertNull(fn.container)
            assertEquals(listOf<Annotation>(Marker("original")), fn.annotations)
            assertEquals(flags.map { it == flag }, listOf(fn.isFinal, fn.isOpen, fn.isAbstract, fn.isInline,
                fn.isOperator, fn.isInfix, fn.isExternal))
        }
        val projected = buildMetadata {
            add(::zero, typeOf<Function0<*>>(), FUNCTION_FINAL, listOf(Marker("index"))) { zero() }
        }.functions.getValue(::zero)
        assertEquals(listOf<Annotation>(Marker("index")), projected.annotations)
        assertFailsWith<IllegalArgumentException> { projected.returnType }
    }

    private class ContextHost {
        fun render(prefix: String, n: Int) = prefix + n
    }

    @OptIn(ExperimentalContextParameters::class)
    @Test fun capturedContextsFollowDispatchAndPrecedeExtensionReceivers() {
        val member = buildMetadata {
            add(ContextHost::render, typeOf<(ContextHost, String, Int) -> String>(), FUNCTION_PRIVATE, emptyList()) {
                (it[0] as ContextHost).render(it[1] as String, it[2] as Int)
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("prefix", PARAMETER_CONTEXT)
            plainParameter("n", PARAMETER_VALUE)
        }.functions.getValue(ContextHost::render)
        val owner = ContextHost()
        val grant = AccessGrant(null, modifiers = 0)
        val bound = BoundFunction(member, owner, arrayOf(">"), identity = owner, guard = grant)
        val key = bound.parameters.single()
        assertEquals("n", key.toString())
        assertEquals(0, key.index)
        assertEquals(member.parameters.last().hashCode(), key.hashCode())
        assertFailsWith<IllegalAccessException> { bound.call(7) }
        grant[bound] = true
        assertEquals(">7", bound.call(7))
        assertEquals(">8", bound.callBy(mapOf(key to 8)))
        val contextOnly = BoundFunction(member, CallableReference.NO_RECEIVER, arrayOf("!"), identity = member, guard = null)
        assertEquals(listOf(null, "n"), contextOnly.parameters.map { it.name })
        assertEquals("!9", contextOnly.call(owner, 9))
        val ordinary = BoundFunction(member, owner)
        assertEquals(KParameter.Kind.CONTEXT, ordinary.parameters.first().kind)
        assertEquals("#1", ordinary.call("#", 1))

        val ref = FunctionReferenceImpl(3, javaClass, "decorate", "decorate(ILjava/lang/String;I)Ljava/lang/String;", 0)
        val extension = buildMetadata {
            add(ref, typeOf<(Int, String, Int) -> String>(), FUNCTION_EXTENSION, emptyList()) {
                "${it[0]}-${it[1]}-${it[2]}"
            }
            plainParameter("context", PARAMETER_CONTEXT)
            plainParameter(null, PARAMETER_EXTENSION)
            plainParameter("last", PARAMETER_VALUE)
        }.functions.getValue(ref)
        val captured = BoundFunction(extension, "x", arrayOf(1), identity = ref, guard = null)
        assertEquals("1-x-2", captured.call(2))
        assertEquals("1-x-3", captured.callBy(mapOf(captured.parameters.single() to 3)))
    }

    private class Broken {
        companion object { init { error("class initialization") } }
    }
    private class BodyFailure {
        init { throw AssertionError("constructor body") }
    }

    @Test fun failedInitializationEscapesWhileAnErrorInTheConstructorBodyIsWrapped() {
        val declarations = buildMetadata {
            add(::Broken, typeOf<() -> Broken>(), FUNCTION_CONSTRUCTOR, emptyList()) { Broken() }
            add(::BodyFailure, typeOf<() -> BodyFailure>(), FUNCTION_CONSTRUCTOR, emptyList()) { BodyFailure() }
        }.functions
        val broken = declarations.getValue(::Broken)
        assertEquals(Broken::class, broken.container)
        // A mutation worker can run the test more than once in the same class loader.
        val failure = assertFailsWith<Error> { broken.call() }
        if (failure is ExceptionInInitializerError) assertEquals("class initialization", failure.cause?.message)
        else assertIs<NoClassDefFoundError>(failure)
        assertFailsWith<NoClassDefFoundError> { broken.call() }
        val body = declarations.getValue(::BodyFailure)
        val target = assertFailsWith<InvocationTargetException> { body.call() }
        assertEquals("constructor body", assertIs<AssertionError>(target.cause).message)
    }

    private class Read(val failure: Throwable?) {
        val data: Int get() = failure?.let { throw it } ?: 42
    }

    @Test fun sharedPropertyReadsDistinguishTheReceiverFromTheTarget() {
        val shared = sharedProperty(Read::class, "data", "getData()I", Read::data)
        val reader = assertNotNull(sharedReader(shared))
        assertNull(sharedReader(Read::data))
        assertEquals(42, reader(Read(null)))
        val failure = IllegalArgumentException("getter")
        val owner = Read(failure)
        assertSame(failure, assertFailsWith<IllegalArgumentException> { reader(owner) })
        val typed = assertIs<KProperty1<Any?, *>>(shared)
        assertSame(failure, assertFailsWith<InvocationTargetException> { typed.get(owner) }.cause)
        assertFailsWith<IllegalArgumentException> { typed.get("foreign") }
        assertFailsWith<NullPointerException> { typed.get(null) }
    }

    private enum class State { ONE }

    @Test fun protectedEnumMembersKeepDistinctJvmSignaturesAndRespectModuleAccess() {
        for ((name, signature) in mapOf("clone" to "clone()Ljava/lang/Object;", "finalize" to "finalize()V")) {
            val ref = ProtectedEnumMethod(State::class.java, name)
            assertEquals(signature, ref.signature)
            val grant = AccessGrant(ref, modifiers = 0)
            grant[ref] = false
            if (Enum::class.java.module.isOpen("java.lang", ref.javaClass.module)) {
                grant[ref] = true
                assertTrue(grant[ref])
            } else {
                assertFailsWith<InaccessibleObjectException> { ref.checkAccess() }
                assertFailsWith<InaccessibleObjectException> { grant[ref] = true }
                assertFalse(grant[ref])
            }
        }
    }
}
