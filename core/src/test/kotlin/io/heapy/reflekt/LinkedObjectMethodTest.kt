package io.heapy.reflekt

import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import java.lang.reflect.InvocationTargetException
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.reflect.*
import kotlin.test.*

class LinkedObjectMethodTest {
    private interface Namesakes {
        fun fRuals(other: Any?): Boolean
        fun iBshCode(): Int
        fun uPString(): String
    }

    private class Ordinary : Namesakes {
        override fun fRuals(other: Any?) = other == "match"
        override fun iBshCode() = 17
        override fun uPString() = "ordinary"
    }

    private fun link(
        child: KClass<*>, contract: KClass<*>, jvm: Boolean, declarations: MetadataBuilder.() -> Unit,
    ) = MetadataBuilder().run {
        val parent = buildMetadata {
            typeParameters(emptyList())
            declarations()
            complete(COMPLETE_FUNCTIONS)
        }
        val base = child.java.superclass
        val edges = if (base == Any::class.java) listOf(contract) else listOf(base.kotlin, contract)
        supertypes(edges.map { classType(it, false, false) })
        complete(COMPLETE_DECLARED_FUNCTIONS)
        val flags = CLASS_LINK_MEMBERS or if (jvm) CLASS_JVM_MEMBER_DISPATCH else 0
        buildFor(child, linkingClass(flags)) { if (it == contract) parent else null }
    }

    private val declared = FUNCTION_DECLARED or FUNCTION_ABSTRACT

    @Test fun collidingJvmSignaturesKeepTheirOwnTargets() {
        // Each name has the same String hash as the corresponding Object method.
        val table = link(Ordinary::class, Namesakes::class, jvm = true) {
            addPlain(Namesakes::fRuals, declared, typeOf<Boolean>(), typeOf<Namesakes>(), typeOf<Any?>()) {
                (it[0] as Namesakes).fRuals(it[1])
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("other", PARAMETER_VALUE)
            addPlain(Namesakes::iBshCode, declared, typeOf<Int>(), typeOf<Namesakes>(), null) {
                (it[0] as Namesakes).iBshCode()
            }
            plainParameter(null, PARAMETER_INSTANCE)
            addPlain(Namesakes::uPString, declared, typeOf<String>(), typeOf<Namesakes>(), null) {
                (it[0] as Namesakes).uPString()
            }
            plainParameter(null, PARAMETER_INSTANCE)
        }
        val methods = table.functions.values.associateBy { it.name }
        val receiver = Ordinary()
        assertEquals(true, methods.getValue("fRuals").call(receiver, "match"))
        val hash = methods.getValue("iBshCode")
        assertEquals(17, hash.call(receiver))
        assertFailsWith<IllegalArgumentException> { hash.call(17) }
        assertEquals("ordinary", methods.getValue("uPString").call(receiver))
    }

    private interface Equality {
        override fun equals(other: Any?): Boolean
    }

    private abstract class Direct : Equality

    @Test fun aThrowingEqualsOnAnUnrelatedReceiverIsATargetFailure() {
        val failure = IllegalArgumentException("inside equals")
        val unrelated = object {
            override fun equals(other: Any?): Boolean = throw failure
            override fun hashCode() = 0
        }
        for (jvm in listOf(false, true)) {
            val table = link(Direct::class, Equality::class, jvm) {
                addPlain(Equality::equals, declared, typeOf<Boolean>(), typeOf<Equality>(), typeOf<Any?>()) {
                    (it[0] as Equality).equals(it[1])
                }
                plainParameter(null, PARAMETER_INSTANCE)
                plainParameter("other", PARAMETER_VALUE)
            }
            val method = table.functions.values.single()
            val (self, other) = method.parameters
            assertEquals(typeOf<Direct>(), self.type)
            assertSame(failure, assertFailsWith<InvocationTargetException> { method.call(unrelated, null) }.cause)
            assertSame(failure, assertFailsWith<InvocationTargetException> {
                method.callBy(mapOf(self to unrelated, other to null))
            }.cause)
        }
    }

    private interface Text {
        override fun toString(): String
    }

    private abstract class Plain : Text
    private open class Base {
        override fun toString() = "from base"
    }
    private class Derived : Base(), Text

    private fun MetadataBuilder.text() {
        addPlain(Text::toString, declared, typeOf<String>(), typeOf<Text>(), null) { (it[0] as Text).toString() }
        plainParameter(null, PARAMETER_INSTANCE)
    }

    @Test fun anUnindexedSuperclassKeepsTheInterfaceReceiverCheck() {
        for (jvm in listOf(false, true)) {
            val table = link(Derived::class, Text::class, jvm) { text() }
            val method = table.functions.values.single()
            assertEquals("from base", method.call(Derived()))
            assertFailsWith<IllegalArgumentException> { method.call("foreign") }
        }
    }

    @Test fun onlyTheDescriptorCallerResolvesAnUnavailableInterfaceSibling() {
        for (jvm in listOf(false, true)) {
            val table = link(Plain::class, Text::class, jvm) {
                text()
                val missing = NoClassDefFoundError("missing/Style").apply {
                    initCause(ClassNotFoundException("missing.Style"))
                }
                val style = FunctionReferenceImpl(1, Text::class.java, "style", "style()Lmissing/Style;", 0)
                addPlain(style, declared, missingType(missing, false), typeOf<Text>(), null) { error("unavailable") }
                plainParameter(null, PARAMETER_INSTANCE)
            }
            val method = table.functions.values.single { it.name == "toString" }
            if (jvm) assertEquals("42", method.call(42))
            else assertEquals("missing/Style", assertFailsWith<NoClassDefFoundError> { method.call(42) }.message)
        }
    }
}
