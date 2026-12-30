package io.heapy.reflekt

import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.model.*
import kotlin.reflect.*
import kotlin.test.*

class DescriptorPropertyTest {
    private class Cell<T>(var value: T? = null)

    private val property = Cell<String>::value

    private fun HeaderClasses.propertyTable(jvmDispatch: Boolean) = with(MetadataBuilder(jvmDispatch)) {
        declare(Cell::class, "T", KVariance.INVARIANT)
        bounds(0, classType(child, false, false))
        val receiver = classType(Cell::class, false, false, KTypeProjection.invariant(parameterType(0, false)))
        val value = parameterType(0, true)
        addPlain(property, FUNCTION_PUBLIC, value, receiver, null) { (it[0] as Cell<*>).value }
        plainParameter(null, PARAMETER_INSTANCE)
        addPlain(property, FUNCTION_PUBLIC or FUNCTION_SETTER, typeOf<Unit>(), receiver, value) { Unit }
        plainParameter(null, PARAMETER_INSTANCE)
        plainParameter("value", PARAMETER_VALUE)
        build()
    }

    @Test fun onlyTheBoundViewSelectsDescriptorsForAJvmProperty() {
        for (access in listOf<(BoundFunction, BoundFunction) -> Unit>(
            { getter, _ -> assertIs<KTypeParameter>(indexedClassifier(getter.returnType)) },
            { getter, _ -> assertNull(getter.call()) },
            { getter, _ -> assertFailsWith<IllegalArgumentException> { getter.call(1) } },
            { _, setter -> assertIs<KTypeParameter>(indexedClassifier(setter.parameters.single().type)) },
            { _, setter -> assertEquals(Unit, setter.call(null)) },
            { _, setter -> assertFailsWith<IllegalArgumentException> { setter.callBy(emptyMap()) } },
        )) {
            val classes = HeaderClasses()
            val table = classes.propertyTable(true)
            val read = table.functions.getValue(property)
            val write = table.setters.getValue(property)
            val cell = Cell<String>()
            val getter = BoundFunction(read, cell)
            val setter = BoundFunction(write, cell)
            assertSame(write.slots, write.parameters)
            assertSame(read.returnType.classifier, indexedClassifier(write.parameters.last().type))
            assertNull(read.call(cell))
            assertEquals(Unit, write.call(cell, null))
            assertTrue(getter.parameters.isEmpty())
            assertEquals("value", setter.parameters.single().name)
            assertSame(getter.returnType, BoundFunction(read, cell).returnType)
            assertNotSame(read.returnType, getter.returnType)
            assertTrue(classes.reads.isEmpty())
            access(getter, setter)
            assertEquals(listOf("child", "base"), classes.reads)
        }
    }

    @Test fun aDescriptorPropertyUsesTheSameVariableWithEitherReceiverShape() {
        for (bound in listOf(false, true)) {
            val classes = HeaderClasses()
            val read = classes.propertyTable(false).functions.getValue(property)
            val getter = BoundFunction(read, Cell<String>())
            assertSame(read.returnType, getter.returnType)
            assertTrue(classes.reads.isEmpty())
            val method: InvocationView = if (bound) getter else read
            assertEquals("T", assertIs<KTypeParameter>(indexedClassifier(method.returnType)).name)
            assertEquals(listOf("child", "base"), classes.reads)
        }
    }
}
