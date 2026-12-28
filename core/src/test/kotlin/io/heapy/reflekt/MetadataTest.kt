package io.heapy.reflekt

import io.heapy.reflekt.model.*
import io.heapy.reflekt.types.allSupertypes
import io.heapy.reflekt.index.unavailableDeclaration
import io.heapy.reflekt.invocation.SharedFunction
import io.heapy.reflekt.invocation.isArgumentOmitted
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.metadata.buildMetadata
import kotlin.reflect.*
import kotlin.test.*

class MetadataTest {
    @Test fun registrationDoesNotExposeMutableTablesToJavaProviders() {
        val leaks = MetadataBuilder::class.java.methods.filter { method ->
            method.parameterCount == 0 && (Map::class.java.isAssignableFrom(method.returnType)
                || Collection::class.java.isAssignableFrom(method.returnType))
        }
        assertEquals(emptyList(), leaks.map { it.name })
    }

    // Deliberately mutate private builder storage after publication to catch aliased tables.
    private fun MetadataBuilder.registrationTable(name: String): MutableMap<*, *> =
        MetadataBuilder::class.java.getDeclaredField(name).apply { isAccessible = true }.get(this) as MutableMap<*, *>

    @Test fun metaAnnotationsBelongToTheirMemberAndFreezeWhenPublished() {
        val builder = MetadataBuilder()
        builder.addPlain(Model::add, 0, typeOf<Int>(), typeOf<Model>(), typeOf<Int>()) { 0 }
        builder.annotationType(Deprecated::class, "example.Route\nexample.Audited")
        val metadata = builder.build()
        val annotations = metadata.annotationTypes!!.getValue(Model::add)
        val names = annotations.getValue(Deprecated::class)
        assertEquals(listOf("example.Route", "example.Audited"), names)
        assertNull(metadata.annotationTypes[::Model])
        assertFailsWith<UnsupportedOperationException> { (names as MutableList).clear() }
        assertFailsWith<UnsupportedOperationException> { (annotations as MutableMap).clear() }
        val tables = builder.registrationTable("annotationTypes")
        (tables[Model::add] as MutableMap<*, *>).clear()
        tables.clear()
        assertEquals(names, metadata.annotationTypes.getValue(Model::add).getValue(Deprecated::class))
    }

    class Model(val value: Int) {
        fun add(number: Int = 2) = value + number
    }

    @Test fun compactMetadataHasTheSameTypesAndParametersAsTheExpandedForm() {
        val data = buildMetadata {
            plainClass(Model::class)
            addAnyMethod(Model::class, "equals", FUNCTION_OPEN or FUNCTION_OPERATOR)
            addAnyMethod(Model::class, "hashCode", FUNCTION_OPEN)
            addAnyMethod(Model::class, "toString", FUNCTION_OPEN)
        }
        assertEquals(typeOf<Model>(), data.starProjectedType)
        assertEquals(listOf(typeOf<Any>()), data.allSupertypes)
        assertEquals(listOf(Any::class), data.superclasses)
        val methods = data.functions.values.associateBy { it.name }
        assertEquals(typeOf<(Model, Any?) -> Boolean>(), methods.getValue("equals").signature)
        assertEquals(typeOf<(Model) -> Int>(), methods.getValue("hashCode").signature)
        assertEquals(typeOf<(Model) -> String>(), methods.getValue("toString").signature)
        val parameters = methods.getValue("equals").parameters
        assertEquals(listOf(null, "other"), parameters.map { it.name })
        assertEquals(listOf(KParameter.Kind.INSTANCE, KParameter.Kind.VALUE), parameters.map { it.kind })
    }

    @Test fun inheritedAnyCallablesDoNotCaptureRegistration() {
        val data = buildMetadata {
            for (name in listOf("equals", "hashCode", "toString")) addAnyMethod(Model::class, name, FUNCTION_OPEN)
        }
        assertEquals(3, data.functions.size)
        for (fn in data.functions.values) {
            // The direct handle must use the final stateless invoker, never capture the mutable builder.
            val direct = assertIs<SharedFunction>(fn.reference)
            assertSame(fn, direct.canonical)
            val fields = fn.body.javaClass.declaredFields.filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }
            assertTrue(fields.isEmpty(), "Unexpected captures on ${fn.name}: $fields")
            val captures = direct.javaClass.declaredFields.filter { Function::class.java.isAssignableFrom(it.type) }
            val values = captures.associate { it.name to it.apply { isAccessible = true }.get(direct) }
            assertEquals(mapOf("canonical" to fn, "pair" to null), values)
        }
    }

    private class Plain {
        fun echo(values: List<String?>?) = values
    }

    @Test fun plainSignaturesRetainArityNullabilityAndNestedTypes() {
        val token = typeOf<List<String?>?>()
        val data = buildMetadata {
            addPlain(::Plain, 0, typeOf<Plain>(), null, null) { Plain() }
            addPlain(::Model, 0, typeOf<Model>(), typeOf<Int>(), null) { Model(it[0] as Int) }
            plainParameter("value", PARAMETER_VALUE)
            addPlain(Plain::echo, 0, token, typeOf<Plain>(), token) { it[1] }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("values", PARAMETER_VALUE)
        }
        assertEquals(typeOf<() -> Plain>(), data.functions.getValue(::Plain).signature)
        assertEquals(typeOf<(Int) -> Model>(), data.functions.getValue(::Model).signature)
        val echo = data.functions.getValue(Plain::echo)
        assertEquals(typeOf<(Plain, List<String?>?) -> List<String?>?>(), echo.signature)
        assertEquals(token, echo.parameters.last().type)
        assertEquals(token, echo.returnType)
        assertNull(echo.call(Plain(), null))
    }

    @Test fun consecutiveCallablesFreezeEachInputsAndDoNotInheritPropertyState() {
        val tags = mutableListOf<Annotation>(Deprecated("first"))
        val builder = MetadataBuilder()
        builder.add(Model::value, typeOf<(Model) -> Int>(), FUNCTION_DECLARED, tags) { (it[0] as Model).value }
        builder.getterAnnotations(tags)
        builder.delegate { "delegate" }
        builder.parameter(null, PARAMETER_INSTANCE, tags)
        builder.addPlain(::Plain, FUNCTION_CONSTRUCTOR, typeOf<Plain>(), null, null) { Plain() }
        tags.clear()
        builder.addPlain(Model::add, 0, typeOf<Int>(), typeOf<Model>(), typeOf<Int>()) { 4 }
        builder.plainParameter(null, PARAMETER_INSTANCE)
        builder.plainParameter("amount", PARAMETER_VALUE)
        val result = builder.build().functions
        val initial = result.getValue(Model::value)
        val getter = assertNotNull(initial.getterAnnotations)
        assertEquals(1, getter.size)
        assertEquals(getter, initial.annotations)
        assertEquals(getter, initial.parameters.single().annotations)
        assertEquals(9, initial.call(Model(9)))
        assertEquals("delegate", assertNotNull(initial.delegate)(emptyArray()))
        val only = result.getValue(::Plain)
        assertTrue(only.parameters.isEmpty() && only.annotations.isEmpty())
        assertEquals(emptyList(), only.getterAnnotations)
        assertNull(only.delegate)
        assertEquals(listOf(null, "amount"), result.getValue(Model::add).parameters.map { it.name })
        assertFailsWith<IllegalArgumentException> { builder.delegate { "late" } }
        assertFailsWith<IllegalArgumentException> { builder.getterAnnotations(emptyList()) }
        assertFailsWith<IllegalArgumentException> { builder.plainParameter(null, PARAMETER_VALUE) }
        assertFailsWith<IllegalStateException> { builder.build() }
    }

    @Test fun everyStoredFieldHasASingleRegistrationMethod() {
        val register = MetadataBuilder::class.java.declaredMethods.groupBy { it.name }
        for (operation in ClassOperation.entries.filter { it.stored }) {
            val method = register.getValue(operation.kotlinName).single()
            assertEquals(1, method.parameterCount)
            assertEquals(Void.TYPE, method.returnType)
        }
    }

    @Test fun varianceDistinguishesAStarFromAnInvariantProjection() {
        val builder = MetadataBuilder()
        assertSame(KTypeProjection.STAR, builder.projection(null, null))
        assertEquals(KTypeProjection.invariant(typeOf<Int>()), builder.projection(KVariance.INVARIANT, typeOf<Int>()))
        assertFailsWith<IllegalArgumentException> { builder.projection(null, typeOf<Int>()) }
    }

    @Test fun aFailedInitializerIsNeverReportedAsAnOptionalDependency() {
        val failure = NoClassDefFoundError("Could not initialize class sample.Owner")
        failure.initCause(ExceptionInInitializerError("failed"))
        assertSame(failure, assertFailsWith<NoClassDefFoundError> { unavailableDeclaration(failure, "sample.Owner") })
    }

    @Test fun snapshotsWithSeveralDeclarationsPreserveOrderAndRejectBackdoorWrites() {
        val owner = MetadataBuilder()
        owner.add(::Model, typeOf<(Int) -> Model>(), 0, emptyList()) { Model(it[0] as Int) }
        owner.add(Model::add, typeOf<(Model, Int) -> Int>(), 0, emptyList()) { 42 }
        val table = owner.build().functions
        owner.registrationTable("functions").clear()
        assertEquals(listOf("<init>", "add"), table.keys.map { it.name })
        assertFails { (table.values as MutableCollection<*>).clear() }
        assertFails { (table.keys as MutableSet<*>).clear() }
        assertEquals(2, table.size)
    }

    @Test fun anInvokerCanBeRegisteredWithoutACompilerPlugin() {
        val source = mutableListOf<Annotation>(Deprecated("fixture"))
        val data = buildMetadata {
            annotations(source)
            add(Model::add, typeOf<(Model, Int) -> Int>(), FUNCTION_FINAL, source) { args ->
                val value = args[0] as Model
                if (isArgumentOmitted(args, 1)) value.add() else value.add(args[1] as Int)
            }
            parameter(null, PARAMETER_INSTANCE, emptyList())
            parameter("number", PARAMETER_VALUE or PARAMETER_OPTIONAL, emptyList())
            complete(COMPLETE_FUNCTIONS)
        }
        source.clear()
        val fn = data.functions.getValue(Model::add)
        assertEquals(1, data.annotations!!.size)
        assertEquals(1, fn.annotations.size)
        assertEquals(7, fn.call(Model(3), 4))
        assertEquals(5, fn.callBy(mapOf(fn.parameters.first() to Model(3))))
        assertFailsWith<IllegalArgumentException> { fn.call(Model(1)) }
        assertFailsWith<IllegalArgumentException> { fn.callBy(emptyMap()) }
        assertFails { (fn.parameters as MutableList<*>).clear() }
        assertFails { (data.functions as MutableMap<*, *>).clear() }
        assertEquals(2, fn.parameters.size)
    }
}
