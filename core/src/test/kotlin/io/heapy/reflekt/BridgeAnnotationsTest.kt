package io.heapy.reflekt

import io.heapy.reflekt.metadata.linking.BridgeLookup
import kotlin.jvm.JvmRepeatable
import kotlin.jvm.internal.FunctionReferenceImpl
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
    private val bridges = BridgeLookup(BridgeChild::class.java)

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
