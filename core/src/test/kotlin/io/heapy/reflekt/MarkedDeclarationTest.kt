package io.heapy.reflekt

import io.heapy.reflekt.invocation.ParameterMetadata
import io.heapy.reflekt.metadata.*
import io.heapy.reflekt.model.*
import kotlin.jvm.internal.ClassBasedDeclarationContainer
import kotlin.reflect.*
import kotlin.test.*

class MarkedDeclarationTest {
    @Test fun anAbsentArgumentPreservesTheLocalMirrorWithoutOpeningItsJvmClass() {
        val mirror = object : KClass<Parent<*>> by Parent::class {}
        val builder = MetadataBuilder()
        val failure = NoClassDefFoundError("missing/Api").apply { initCause(ClassNotFoundException("missing.Api")) }
        val absent = builder.missingType(failure, true)
        val token = builder.classType(mirror, false, false, KTypeProjection.invariant(absent))
        assertSame<KClassifier?>(mirror, token.classifier)
        assertSame(absent, token.arguments.single().type)
        assertNull(absent.classifier)
    }

    private open class Parent<T> { fun relay(value: T): T = value }
    private class Plain : Parent<List<(String) -> Int>>()
    private class Marked : Parent<List<String.() -> Int>>()

    @Test fun substitutionMarksOnlyTheSlotsWhichAcquireAnExtensionReceiver() {
        val parent = buildMetadata {
            declare(Parent::class, "T", KVariance.INVARIANT)
            bounds(0, typeOf<Any?>())
            val slot = parameterType(0, false)
            val owner = classType(Parent::class, false, false, KTypeProjection.invariant(slot))
            addPlain(Parent<Any?>::relay, FUNCTION_DECLARED or FUNCTION_FINAL, slot, owner, slot) { it[1] }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("value", PARAMETER_VALUE)
            complete(COMPLETE_FUNCTIONS)
        }
        val builder = MetadataBuilder()
        val plain = typeOf<(String) -> Int>()
        val marked = builder.extensionType(plain, ExtensionFunctionType())
        for ((owner, token) in listOf(Plain::class to plain, Marked::class to marked)) {
            val expected = token === marked
            val list = builder.classType(List::class, false, false, KTypeProjection.invariant(token))
            val edge = declaredParent(owner) { it.classType(Parent::class, false, false, KTypeProjection.invariant(list)) }
            val child = MetadataBuilder().apply { supertypes(listOf(edge)) }
                .buildFor(owner, linkingClass(CLASS_LINK_MEMBERS)) { parent }
            val fn = child.functions.values.single()
            assertFalse(fn.isDeclared)
            assertTrue(fn.isFinal)
            assertEquals(expected, fn.hasMarkedReturn)
            val (receiver, value) = fn.parameters
            assertFalse(assertIs<ParameterMetadata>(receiver).hasMarkedType)
            assertEquals(expected, assertIs<ParameterMetadata>(value).hasMarkedType)
            assertEquals(KParameter.Kind.VALUE, value.kind)
            for (projected in listOf(value.type, fn.returnType)) {
                assertEquals(list, projected)
                val argument = assertNotNull(projected.arguments.single().type)
                assertEquals(expected, argument.annotationSource().annotations.singleOrNull() is ExtensionFunctionType)
            }
        }
        assertFalse(parent.functions.values.single().hasMarkedReturn)
    }

    @Test fun definiteWrappersPreserveLocalMarkersAndForeignTokensOwnTheirAnnotations() {
        val marked = MetadataBuilder().extensionType(typeOf<(String) -> Int>(), ExtensionFunctionType())
        assertTrue(DefinitelyNotNull(marked).hasTypeMarkers())
        assertFalse(DefinitelyNotNull(typeOf<List<*>>()).hasTypeMarkers())
        val external = object : KType by marked {
            override val annotations = listOf(Deprecated("external"))
        }
        assertFalse(external.hasTypeMarkers())
        assertSame(external, external.annotationSource())
        assertSame(external, DefinitelyNotNull(external).annotationSource())
    }

    private class Mirror<T : Any>(private val owner: KClass<T>) : KClass<T> by owner, ClassBasedDeclarationContainer {
        override val jClass: Class<*> get() = owner.java
    }

    @Test fun jvmMirrorsProduceStandardTokensAcrossFactoryAritiesAndNullability() {
        val builder = MetadataBuilder()
        for (expected in listOf(typeOf<String>(), typeOf<List<*>>(), typeOf<Map<*, *>>(),
            typeOf<Triple<*, *, *>>(), typeOf<Map<*, *>?>())) {
            val mirror = Mirror(expected.classifier as KClass<*>)
            val actual = builder.classType(mirror, expected.isMarkedNullable, false, *expected.arguments.toTypedArray())
            assertEquals(expected, actual)
            assertEquals(expected.classifier, actual.classifier)
            assertEquals(expected.arguments, actual.arguments)
        }
    }
}
