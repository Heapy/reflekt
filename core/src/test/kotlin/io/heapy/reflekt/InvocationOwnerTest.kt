package io.heapy.reflekt

import io.heapy.reflekt.invocation.intArgument
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.reflect.typeOf
import kotlin.test.*

class InvocationOwnerTest {
    private class Owner(val first: Int = 0, val second: Int) {
        fun member() = Unit

        companion object {
            init { error("owner initializer") }
            @JvmStatic fun checked(value: Int) = value
            @JvmStatic suspend fun raw() = Unit
        }
    }

    // Give each test a new JVM initialization state, even in a reused mutation worker.
    private fun freshOwner(): Class<*> {
        val original = Owner::class.java
        return ScopeClasses(original.classLoader, original.name).loadClass(original.name)
    }

    private fun assertFailedOwner(call: () -> Any?) {
        val first = assertFailsWith<ExceptionInInitializerError> { call() }
        assertIs<IllegalStateException>(first.cause)
        assertEquals("owner initializer", first.cause?.message)
        assertFailsWith<NoClassDefFoundError> { call() }
    }

    @Test fun rejectedInstanceReceiverLeavesTheOwnerUninitialized() {
        val owner = freshOwner()
        val reference = FunctionReferenceImpl(1, owner, "member", "member()V", 0)
        val fn = buildMetadata {
            add(reference, typeOf<(Owner) -> Unit>(), FUNCTION_CHECKED_BODY, emptyList()) {
                require(it[0] is Owner)
                error("Unexpected valid receiver")
            }
            plainParameter(null, PARAMETER_INSTANCE)
        }.functions.getValue(reference)
        assertFailsWith<IllegalArgumentException> { fn.call(Any()) }
        assertFailedOwner { Class.forName(owner.name, true, owner.classLoader) }
    }

    @Test fun rejectedContinuationInitializesStaticOwnerAfterArityCheck() {
        val reference = FunctionReferenceImpl(1, freshOwner(), "raw", "raw(Lkotlin/coroutines/Continuation;)Ljava/lang/Object;", 0)
        val fn = buildMetadata {
            add(reference, typeOf<() -> Unit>(), FUNCTION_STATIC or FUNCTION_SUSPEND, emptyList()) {
                error("Invalid continuation reached the invoker")
            }
        }.functions.getValue(reference)
        assertFailsWith<IllegalArgumentException> { fn.call() }
        assertFailedOwner { fn.call("not a continuation") }
    }

    @Test fun namedConstructorFailureInitializesAfterBindingButBeforeDefaults() {
        val reference = FunctionReferenceImpl(2, freshOwner(), "<init>", "<init>(II)V", 0)
        val fn = buildMetadata {
            add(reference, typeOf<(Int, Int) -> Owner>(), FUNCTION_CONSTRUCTOR, emptyList()) {
                error("Invalid slot reached the default")
            }
            plainParameter("first", PARAMETER_VALUE or PARAMETER_OPTIONAL)
            plainParameter("second", PARAMETER_VALUE)
        }.functions.getValue(reference)
        assertFailsWith<IllegalArgumentException> { fn.callBy(emptyMap()) }
        val invalid = mapOf(fn.parameters.last() to "bad")
        assertFailedOwner { fn.callBy(invalid) }
    }

    @Test fun checkedConversionInitializesTheStaticOwnerWithoutCallingItsBody() {
        val reference = FunctionReferenceImpl(1, freshOwner(), "checked", "checked(I)I", 0)
        val fn = buildMetadata {
            add(reference, typeOf<(Int) -> Int>(), FUNCTION_STATIC or FUNCTION_CHECKED_BODY, emptyList()) {
                val converted = intArgument(it[0])
                error("Unexpected conversion of null to $converted")
            }
            plainParameter("value", PARAMETER_VALUE)
        }.functions.getValue(reference)
        assertFailsWith<IllegalArgumentException> { fn.call(1, 2) }
        assertFailedOwner { fn.call(null) }
    }
}
