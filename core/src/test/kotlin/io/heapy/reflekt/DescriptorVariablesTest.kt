package io.heapy.reflekt

import io.heapy.reflekt.invocation.BoundFunction
import io.heapy.reflekt.invocation.GeneratedFunction
import io.heapy.reflekt.invocation.annotationTable
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.model.*
import kotlin.reflect.*
import kotlin.test.*

class DescriptorVariablesTest {
    private class Carrier {
        fun copy(value: Int) = value
    }

    private fun HeaderClasses.method(jvmDispatch: Boolean = false): GeneratedFunction {
        val key = Carrier::copy
        val builder = MetadataBuilder(jvmDispatch)
        with(builder) {
            declare(key, "T", KVariance.INVARIANT)
            declare(key, "R", KVariance.INVARIANT)
            val left = classType(loadClass(HeaderCases.Left::class.java.name).kotlin, false, false)
            bounds(0, parameterType(1, false), classType(List::class, false, false, KTypeProjection.invariant(left)))
            bounds(1, classType(child, false, false))
            // Both bounds are observable even though neither variable is an input.
            add(key, typeOf<(Carrier, Int) -> Int>(), FUNCTION_PUBLIC, emptyList()) { args -> args[1] }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("value", PARAMETER_VALUE)
        }
        return builder.build().functions.getValue(key)
    }

    @Test fun descriptorSubstitutionWaitsForTheFirstMethodType() {
        for (access in listOf<(GeneratedFunction) -> Unit>(
            { assertEquals(typeOf<Int>(), it.returnType) },
            { assertEquals(listOf("T", "R"), it.typeParameters.map(KTypeParameter::name)) },
            { assertEquals(typeOf<Int>(), it.parameters.last().type) },
            { assertEquals("value", it.parameters.last().toString()) },
            { assertEquals(typeOf<Int>(), BoundFunction(it, Carrier()).parameters.single().type) },
        )) {
            val classes = HeaderClasses()
            val method = classes.method()
            val (instance, value) = method.parameters
            assertEquals(2, method.variables.size)
            assertEquals(typeOf<Carrier>(), instance.type)
            assertEquals(emptyList(), value.annotationTable())
            assertEquals(emptyList(), value.annotations)
            assertTrue(classes.reads.isEmpty())
            access(method)
            assertEquals(listOf("left", "child", "base"), classes.reads)
        }
    }

    @Test fun jvmTypesAndConstructorVariablesDoNotResolveDescriptorBounds() {
        val classes = HeaderClasses()
        val method = classes.method(jvmDispatch = true)
        assertSame(method.slots, method.parameters)
        assertEquals(2, method.typeParameters.size)
        assertEquals(method.parameters.last().type, method.returnType)

        val builder = MetadataBuilder(false)
        builder.declare(Carrier::class, "T", KVariance.INVARIANT)
        builder.bounds(0, builder.classType(classes.child, false, false))
        builder.addPlain(::Carrier, FUNCTION_CONSTRUCTOR, typeOf<Carrier>(), null, null) { Carrier() }
        val constructor = builder.build().functions.getValue(::Carrier)
        assertEquals("T", constructor.typeParameters.single().name)
        assertEquals(typeOf<Carrier>(), constructor.returnType)
        assertTrue(classes.reads.isEmpty())
    }

    @Test fun keysSurviveRebuildingTheDeclarationWithoutResolvingAnyBounds() {
        val classes = HeaderClasses()
        val previous = classes.method()
        val current = classes.method()
        assertEquals(previous.parameters, current.slots)
        assertEquals(current.slots, previous.parameters)
        assertEquals(previous.parameters.hashCode(), current.slots.hashCode())
        val (instance, value) = previous.parameters
        assertEquals(73, current.callBy(mapOf(instance to Carrier(), value to 73)))
        assertTrue(classes.reads.isEmpty())
    }
}
