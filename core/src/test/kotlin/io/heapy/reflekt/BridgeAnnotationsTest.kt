package io.heapy.reflekt

import io.heapy.reflekt.metadata.linking.BridgeLookup
import kotlin.jvm.JvmRepeatable
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.reflect.KFunction
import kotlin.test.*

@Repeatable
internal annotation class BridgeStep(val label: String)

@JvmRepeatable(BridgeMarks::class)
internal annotation class BridgeMark(val label: String)
internal annotation class BridgeMarks(val value: Array<BridgeMark>)

private interface BridgePort<T> {
    @BridgeStep("first") @BridgeStep("second")
    @BridgeMark("a") @BridgeMark("b")
    fun exchange(@BridgeStep("one") @BridgeStep("two") value: T): T

    @get:BridgeStep("reader")
    @set:BridgeStep("writer")
    @setparam:BridgeStep("argument")
    var status: T

    @set:BridgeStep("ready")
    var isReady: T
}

private open class BridgeService {
    fun exchange(value: String) = value
    var status = ""
    var isReady = ""
}

private class BridgeChild : BridgePort<String>, BridgeService() {
    fun exchange(value: Int): Int = value
}

class BridgeAnnotationsTest {
    private class Optional
    private class Incomplete {
        fun unrelated(input: Optional) = input
    }

    @Test fun unmappableKeysDoNotResolveUnrelatedOptionalMethodTypes() {
        val original = Incomplete::class.java
        val loader = object : ScopeClasses(original.classLoader, original.name) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name == Optional::class.java.name) throw ClassNotFoundException(name)
                return super.loadClass(name, resolve)
            }
        }
        val owner = loader.loadClass(original.name)
        assertFailsWith<NoClassDefFoundError> { owner.declaredMethods }
        val lookup = BridgeLookup(owner)
        val opaque = object : KFunction<String> by BridgeService::toString {}
        assertNull(lookup.find(opaque))
        assertNull(lookup.find(BridgePort<String>::exchange, setter = true))
    }

    private val bridges = BridgeLookup(BridgeChild::class.java)

    private class Delayed {
        // JUnit may inspect annotations in the discovery loader.
        enum class OnRead { YES; init { if (javaClass.classLoader is ScopeClasses) error("method") } }
        enum class OnInput { YES; init { if (javaClass.classLoader is ScopeClasses) error("parameter") } }
        annotation class Read(val signal: OnRead)
        annotation class Input(val signal: OnInput)

        interface Contract<T> {
            @Read(OnRead.YES) fun apply(@Input(OnInput.YES) x: T): T
        }
        open class Service { fun apply(x: String) = x }
        class Child : Contract<String>, Service()
    }

    @Test fun matchingAFrozenBridgeDefersEachAnnotationFailureToItsOwnRead() {
        val source = Delayed::class.java
        for (argumentFirst in listOf(false, true)) {
            val loader = ScopeClasses(source.classLoader, source.name)
            val owner = loader.loadClass(Delayed.Child::class.java.name)
            val lookup = BridgeLookup(owner)
            val key = FunctionReferenceImpl(2, owner, "apply", "apply(Ljava/lang/Object;)Ljava/lang/Object;", 0)
            val method = assertNotNull(lookup.find(key))
            val annotations = method.declaration()
            val input = method.parameter(1)
            val reads = listOf(annotations to "method", input to "parameter")
            for ((rows, marker) in if (argumentFirst) reads.reversed() else reads) {
                val failure = assertFailsWith<ExceptionInInitializerError> { rows.size }
                assertEquals(marker, failure.cause?.message)
                assertFailsWith<NoClassDefFoundError> { rows.single() }
            }
        }
    }

    @Test
    fun expandsOnlyKotlinRepeatableContainersInDeclarationOrder() {
        val method = assertNotNull(bridges.find(BridgePort<String>::exchange))
        assertEquals(listOf(BridgeStep("first"), BridgeStep("second"),
            BridgeMarks(arrayOf(BridgeMark("a"), BridgeMark("b")))), method.declaration())
        assertEquals(listOf(BridgeStep("one"), BridgeStep("two")), method.parameter(1))
    }

    @Test
    fun findsBothWriterFormsAndKeepsSetterParameterAnnotationsSeparate() {
        val property = BridgePort<String>::status
        val reader = assertNotNull(bridges.find(property))
        val writer = assertNotNull(bridges.find(property, setter = true))
        assertEquals(listOf(BridgeStep("reader")), reader.declaration())
        assertEquals(listOf(BridgeStep("writer")), writer.declaration())
        assertEquals(listOf(BridgeStep("argument")), writer.parameter(1))
        val booleanWriter = assertNotNull(bridges.find(BridgePort<String>::isReady, setter = true))
        assertEquals(listOf(BridgeStep("ready")), booleanWriter.declaration())
    }

    @Test
    fun requiresAnActualBridgeWithTheCompleteDescriptor() {
        fun exchange(descriptor: String) =
            FunctionReferenceImpl(2, BridgeChild::class.java, "exchange", "exchange$descriptor", 0)
        assertNull(bridges.find(exchange("(I)I")))
        assertNull(bridges.find(exchange("(Ljava/lang/Object;)Ljava/lang/String;")))
        assertNull(bridges.find(BridgePort<String>::exchange, setter = true))
        assertNull(BridgeLookup(BridgeService::class.java).find(BridgePort<String>::exchange))
    }
}
