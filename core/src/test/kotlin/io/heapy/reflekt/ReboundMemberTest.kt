package io.heapy.reflekt

import io.heapy.reflekt.metadata.*
import io.heapy.reflekt.model.*
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.reflect.*
import kotlin.test.*

class ReboundMemberTest {
    private interface Envelope<T>
    private class Receipt(val origin: String) : Envelope<String>
    private interface Contract { fun snapshot(): Envelope<String> }
    private open class Producer { open fun snapshot() = Receipt("producer") }
    private class Client : Producer(), Contract

    private annotation class Origin

    private fun MetadataBuilder.snapshot(
        owner: KClass<*>, result: KType, flags: Int, label: String, method: String = "snapshot",
    ) {
        val descriptor = (result.classifier as KClass<*>).java.descriptorString()
        val key = FunctionReferenceImpl(1, owner.java, "snapshot", "$method()$descriptor", 0)
        addPlain(key, flags, result, classType(owner, false, false), null) { Receipt(label) }
        plainParameter(null, PARAMETER_INSTANCE)
        annotationType(Origin::class, label)
    }

    private fun link(
        jvm: Boolean, reverse: Boolean, internal: Boolean = false, previous: MetadataBuilder.() -> Unit = {},
    ): ClassMetadata {
        val contract = Contract::class to buildMetadata {
            typeParameters(emptyList())
            snapshot(Contract::class, typeOf<Envelope<String>>(), FUNCTION_DECLARED or FUNCTION_ABSTRACT, "contract")
            complete(COMPLETE_FUNCTIONS)
        }
        val producer = Producer::class to buildMetadata {
            typeParameters(emptyList())
            val flags = FUNCTION_DECLARED or FUNCTION_OPEN
            if (internal) snapshot(Producer::class, typeOf<Receipt>(), flags or FUNCTION_INTERNAL, "producer", "snapshot\$lib")
            else snapshot(Producer::class, typeOf<Receipt>(), flags, "producer")
            complete(COMPLETE_FUNCTIONS)
        }
        val tables = if (reverse) mapOf(producer, contract) else mapOf(contract, producer)
        val flags = CLASS_LINK_MEMBERS or if (jvm) CLASS_JVM_MEMBER_DISPATCH else 0
        return MetadataBuilder().apply {
            supertypes(tables.keys.map { classType(it, false, false) })
            complete(COMPLETE_DECLARED_FUNCTIONS)
            previous()
        }.buildFor(Client::class, linkingClass(flags), tables::get)
    }

    @Test fun anUnindexedGenericResultDoesNotObscureTheConcreteImplementation() {
        // The installed tables contain neither return class. The JVM hierarchy still proves covariance.
        for (jvm in listOf(false, true)) for (reverse in listOf(false, true)) {
            val table = link(jvm, reverse)
            val chosen = table.functions.values.single()
            assertTrue(table.knowsFunctions)
            assertEquals(Client::snapshot, chosen.reference)
            assertEquals(typeOf<Receipt>(), chosen.returnType)
            assertEquals(typeOf<Client>(), chosen.parameters.single().type)
            assertTrue(chosen.isOpen)
            assertEquals("producer", (chosen.call(Client()) as Receipt).origin)
            assertEquals(listOf("producer"), table.annotationTypes!!.getValue(chosen.reference)[Origin::class])
        }
    }

    @Test fun aNewInternalNamesakeCannotDisplaceTheOnlyPublicEntryInAnOlderClient() {
        // Exactly one JVM key is new. A second merge in the opposite direction cannot repair a missed match.
        for (publicSnapshot in listOf(false, true)) for (jvm in listOf(false, true)) {
            val table = link(jvm, reverse = !publicSnapshot, internal = true) {
                if (publicSnapshot) snapshot(Client::class, typeOf<Envelope<String>>(), FUNCTION_OPEN, "old")
                else snapshot(Client::class, typeOf<Receipt>(), FUNCTION_OPEN or FUNCTION_INTERNAL, "old", "snapshot\$lib")
            }
            assertTrue(table.knowsFunctions)
            val methods = table.functions.values
            val public = methods.single { it.visibility == KVisibility.PUBLIC }
            assertEquals(typeOf<Envelope<String>>(), public.returnType)
            assertEquals("contract", (public.call(Client()) as Receipt).origin)
            assertEquals(listOf("contract"), table.annotationTypes!!.getValue(public.reference)[Origin::class])
            assertEquals(if (jvm) 2 else 1, methods.size)
            if (jvm) {
                val hidden = methods.single { it.visibility == KVisibility.INTERNAL }
                assertEquals(typeOf<Receipt>(), hidden.returnType)
                assertEquals("producer", (hidden.call(Client()) as Receipt).origin)
            }
        }
    }
}
