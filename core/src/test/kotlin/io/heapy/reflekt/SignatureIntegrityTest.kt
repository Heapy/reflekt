package io.heapy.reflekt

import io.heapy.reflekt.metadata.linking.buildFor
import io.heapy.reflekt.invocation.sharedFunctionReference
import io.heapy.reflekt.metadata.*
import io.heapy.reflekt.model.*
import kotlin.reflect.*
import kotlin.test.*

class SignatureIntegrityTest {
    private open class Parent<T> { fun <U : T> read(value: U): T = value }
    private class Child : Parent<String>()
    private class Removed<V>
    private enum class Missing { BOUND, RETURN }

    private fun read(owner: KClass<*>) =
        sharedFunctionReference(owner, "read", "read(Ljava/lang/Object;)Ljava/lang/Object;", 2)

    private fun parent(missing: Missing?): ClassMetadata {
        val stale = MetadataBuilder().apply { declare(Removed::class, "V", KVariance.INVARIANT) }
            .parameterType(0, false)
        return buildMetadata {
            declare(Parent::class, "T", KVariance.INVARIANT)
            bounds(0, typeOf<Any?>())
            val outer = parameterType(0, false)
            val owner = classType(Parent::class, false, false, KTypeProjection.invariant(outer))
            val key = read(Parent::class)
            declare(key, "U", KVariance.INVARIANT)
            bounds(1, if (missing == Missing.BOUND) stale else outer)
            val result = if (missing == Missing.RETURN) stale else outer
            addPlain(key, FUNCTION_DECLARED, result, owner, parameterType(1, false)) { it[1] }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("value", PARAMETER_VALUE)
            complete(COMPLETE_FUNCTIONS)
        }
    }

    @Test fun anOpaqueFunctionFailsBeforeItsExtensionArgumentsAreRead() {
        val opaque = object : KType by typeOf<(String) -> Int>() {
            override val classifier: KClassifier? = null
            override val arguments: List<KTypeProjection> get() = error("Inspected an opaque function")
        }
        assertFailsWith<IllegalArgumentException> { MetadataBuilder().extensionType(opaque, ExtensionFunctionType()) }
    }

    @Test fun anUnboundMethodBoundOrResultLeavesTheWholeCompiledRowIntact() {
        for (missing in Missing.entries + null) {
            val original = read(Child::class)
            val installed = parent(missing)
            val linked = MetadataBuilder().apply {
                complete(COMPLETE_DECLARED_FUNCTIONS)
                supertypes(listOf(typeOf<Parent<String>>()))
                addPlain(original, 0, typeOf<String>(), typeOf<Child>(), typeOf<String>()) { "compiled" }
                plainParameter(null, PARAMETER_INSTANCE)
                plainParameter("value", PARAMETER_VALUE)
            }.buildFor(Child::class, linkingClass(CLASS_LINK_MEMBERS)) { installed }
            val row = linked.functions.values.single()
            assertSame(original, row.reference)
            assertEquals(missing == null, linked.knowsFunctions)
            assertEquals(typeOf<String>(), row.returnType)
            if (missing == null) {
                val method = row.typeParameters.single()
                assertEquals(typeOf<String>(), method.upperBounds.single())
                assertEquals(method, row.parameters.last().type.classifier)
                assertEquals("installed", row.call(Child(), "installed"))
            } else {
                assertTrue(row.typeParameters.isEmpty())
                assertEquals(typeOf<String>(), row.parameters.last().type)
                assertEquals("compiled", row.call(Child(), "installed"))
            }
        }
    }

    @Test fun aNewGenericMethodHasAnInvokableReferenceWithoutACompiledChildKey() {
        val source = parent(null)
        val linked = MetadataBuilder().apply {
            supertypes(listOf(typeOf<Parent<String>>()))
            complete(COMPLETE_DECLARED_FUNCTIONS)
        }.buildFor(Child::class, linkingClass(CLASS_LINK_MEMBERS)) { source }.linkShared()
        val method = linked.functions.values.single()
        val call = assertIs<Function2<Child, String, *>>(method.reference)
        val instance = Child()
        assertEquals("typed", call(instance, "typed"))
        assertEquals("reflective", method.call(instance, "reflective"))
    }

    @Test fun missingOrUnrelatedEdgesCannotOpenAnUnrelatedProvider() {
        for (edge in listOf(null, typeOf<Removed<String>>())) {
            val linked = MetadataBuilder().apply {
                if (edge != null) supertypes(listOf(edge))
                complete(COMPLETE_DECLARED_FUNCTIONS)
            }.buildFor(Child::class, linkingClass(CLASS_LINK_MEMBERS)) { error("Opened $it") }
            assertFalse(linked.knowsFunctions)
        }
    }

    @Test fun identityEqualityOnAForeignParameterDoesNotMakeItDefinitelyNonNull() {
        val builder = MetadataBuilder().apply {
            declare(Parent::class, "T", KVariance.INVARIANT)
            bounds(0, typeOf<Any?>())
        }
        val value = builder.parameterType(0, false)
        val parameter = value.classifier as KTypeParameter
        val foreign = object : KType by value {}
        val argument = typeOf<String?>()
        val bindings = mapOf(parameter to KTypeProjection.invariant(argument))
        assertSame(argument, foreign.project(bindings))
        val definite = builder.definiteParameterType(0)
        assertEquals("T & Any", definite.toString())
        assertFalse(assertNotNull(definite.project(bindings)).isMarkedNullable)
    }

    @Test fun aNonNullForeignArgumentRetainsItsOwnIdentityAndAnnotations() {
        val builder = MetadataBuilder().apply { declare(Parent::class, "T", KVariance.INVARIANT) }
        val strict = builder.definiteParameterType(0)
        val parameter = strict.classifier as KTypeParameter
        val replacement = object : KType by typeOf<String>() {
            override val annotations = listOf(Deprecated("type marker"))
        }
        val result = assertIs<DefinitelyNotNull>(strict.project(mapOf(parameter to KTypeProjection.invariant(replacement))))
        assertSame(replacement, result.raw)
        assertEquals(replacement.toString(), result.toString())
        assertEquals(replacement.annotations, result.annotations)
    }

    @Test fun aLocalProjectionRetainsItsOwnersMirrorWithoutRequestingAJvmClass() {
        val mirror = object : KClass<Parent<*>> by Parent::class {}
        val builder = MetadataBuilder().apply { declare(Parent::class, "T", KVariance.INVARIANT) }
        for (argument in listOf(typeOf<String>(), builder.definiteParameterType(0))) {
            val type = builder.classType(mirror, false, false, KTypeProjection.invariant(argument))
            assertSame<KClassifier?>(mirror, type.classifier)
            assertSame(argument, type.arguments.single().type)
            assertSame(type, type.freezeProjection())
        }
    }
}
