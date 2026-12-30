package io.heapy.reflekt

import io.heapy.reflekt.invocation.BoundFunction
import io.heapy.reflekt.invocation.DescriptorVariables
import io.heapy.reflekt.invocation.GeneratedFunction
import io.heapy.reflekt.invocation.annotationTable
import io.heapy.reflekt.invocation.indexedClassifier
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.model.*
import java.util.IdentityHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.reflect.*
import kotlin.test.*

class DescriptorVariablesTest {
    @Test fun onlyDescriptorDispatchSchedulesBoundChecksForGenericMethods() {
        for (jvm in listOf(false, true)) {
            val classes = HeaderClasses()
            val fn = classes.method(jvm)
            assertEquals(!jvm, fn.hasCallerMetadata)
            assertEquals(42, fn.call(Carrier(), 42))
            assertEquals(if (jvm) emptyList() else listOf("left", "child", "base"), classes.reads)
        }
    }

    @Test fun explicitEmptyOwnerParametersKeepPlainCallsOnTheirOriginalSlots() {
        for (jvm in listOf(false, true)) {
            val builder = MetadataBuilder(jvm)
            builder.plainClass(Carrier::class)
            builder.addPlain(Carrier::copy, FUNCTION_PUBLIC, typeOf<Int>(), typeOf<Carrier>(), typeOf<Int>()) { it[1] }
            builder.plainParameter(null, PARAMETER_INSTANCE)
            builder.plainParameter("value", PARAMETER_VALUE)
            val fn = builder.build().functions.getValue(Carrier::copy)
            assertFalse(fn.hasCallerMetadata)
            assertSame(fn.slots, fn.parameters)
            assertEquals(7, fn.callBy(mapOf(fn.slots[0] to Carrier(), fn.slots[1] to 7)))
        }
    }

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

    @Test fun concurrentFirstReadsRetainOneSetOfKeysForIdentityMaps() {
        val source = HeaderClasses().method()
        val start = CountDownLatch(2)
        var armed = false
        val slots = object : AbstractList<KParameter>() {
            override val size = source.slots.size
            override fun get(index: Int): KParameter {
                if (armed && index == 0) {
                    start.countDown()
                    assertTrue(start.await(10, TimeUnit.SECONDS))
                }
                return source.slots[index]
            }
        }
        val method = GeneratedFunction(source.reference, source.signature, source.bits, source.metadata,
            source.generics, source.body, slots, null, null)
        armed = true
        val pool = Executors.newFixedThreadPool(2)
        try {
            val reads = List(2) { pool.submit<List<KParameter>> { method.parameters } }
            for (keys in reads.map { it.get(15, TimeUnit.SECONDS) }) {
                val args = IdentityHashMap<KParameter, Any?>()
                args[keys.first()] = Carrier()
                args[keys.last()] = 42
                assertEquals(42, method.callBy(args))
                assertSame(keys, method.parameters)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun indexingMethodVariablesNeverResolvesBounds() {
        val classes = HeaderClasses()
        val method = classes.method()
        val headers = assertIs<DescriptorVariables>(method.generics)
        val variables: List<Any?> = method.variables
        assertSame(headers.source, variables)
        val (first, second) = variables
        assertNotEquals(first, second)
        assertTrue(first in variables)
        assertTrue(second in variables)
        assertEquals(1, variables.indexOf(second))
        assertEquals(1, variables.lastIndexOf(second))
        for (other in listOf(null, "R", Generic<String>().native().classifier)) {
            assertFalse(other in variables)
            assertEquals(-1, variables.indexOf(other))
            assertEquals(-1, variables.lastIndexOf(other))
        }
        assertTrue(classes.reads.isEmpty())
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

    @Test fun regeneratedKeysStayColdUntilTheCallerNeedsTheirTypes() {
        val classes = HeaderClasses()
        val previous = classes.method()
        val current = classes.method()
        assertEquals(previous.parameters, current.slots)
        assertEquals(current.slots, previous.parameters)
        assertEquals(previous.parameters.hashCode(), current.slots.hashCode())
        val (instance, value) = previous.parameters
        assertTrue(classes.reads.isEmpty())
        assertEquals(73, current.callBy(mapOf(instance to Carrier(), value to 73)))
        assertEquals(listOf("left", "child", "base"), classes.reads)
    }

    private class Generic<T> {
        fun copy(value: T) = value
        fun native() = typeOf<List<T>>().arguments.single().type!!
    }

    private class Table<T : Map<*, *>, V : T> {
        fun select(value: V): T = value
    }

    @Test fun onlyClassBoundsWithAnObservableNestedHeaderNeedADeferredClassifier() {
        for (annotated in listOf(false, true)) {
            val classes = HeaderClasses()
            val key = Table<Map<*, *>, Map<*, *>>::select
            val builder = MetadataBuilder(false)
            with(builder) {
                declare(Table::class, "T", KVariance.INVARIANT)
                declare(Table::class, "V", KVariance.INVARIANT)
                val value = if (annotated) classType(classes.child, false, false) else typeOf<String>()
                val column = classType(List::class, false, false, KTypeProjection.invariant(value))
                bounds(0, classType(Map::class, false, false, KTypeProjection.STAR, KTypeProjection.invariant(column)))
                bounds(1, parameterType(0, false))
                addPlain(key, FUNCTION_PUBLIC, parameterType(0, false), typeOf<Table<*, *>>(), parameterType(1, false)) { it[1] }
                plainParameter(null, PARAMETER_INSTANCE)
                plainParameter("value", PARAMETER_VALUE)
            }
            val method = builder.build().functions.getValue(key)
            val input = method.parameters.last().type
            assertSame(method.slots.last().type.classifier, indexedClassifier(input))
            val raw = method.signature.arguments.last().type!!
            val result = method.returnType
            assertTrue(classes.reads.isEmpty())
            val classifier = assertIs<KTypeParameter>(indexedClassifier(result))
            assertEquals(if (annotated) listOf("child", "base") else emptyList(), classes.reads)
            if (annotated) assertNotSame(raw.classifier, classifier) else assertSame(raw.classifier, classifier)
            assertEquals(raw, result)
            assertEquals(result, raw)
            assertEquals(raw.hashCode(), result.hashCode())
        }
    }

    private fun HeaderClasses.combined(jvm: Boolean = false, optional: Boolean = false): GeneratedFunction {
        val key = Generic<String>::copy
        val builder = MetadataBuilder(jvm)
        with(builder) {
            declare(Generic::class, "T", KVariance.INVARIANT)
            declare(key, "R", KVariance.INVARIANT)
            bounds(0, classType(child, false, false))
            bounds(1, classType(loadClass(HeaderCases.Left::class.java.name).kotlin, false, false))
            val value = parameterType(0, true)
            val receiver = classType(Generic::class, false, false, KTypeProjection.invariant(value))
            addPlain(key, FUNCTION_PUBLIC, typeOf<Int>(), receiver, value) { 17 }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("value", PARAMETER_VALUE or if (optional) PARAMETER_OPTIONAL else 0)
        }
        return builder.build().functions.getValue(key)
    }

    @Test fun missingKeyDescriptionsVisitTheReceiverBeforeTheMethodBounds() {
        for (jvm in listOf(false, true)) for (render in listOf(false, true)) {
            val classes = HeaderClasses()
            val fn = classes.combined(jvm)
            val (instance, value) = fn.parameters
            assertTrue(classes.reads.isEmpty())
            if (render) assertEquals("value", value.toString())
            else assertFailsWith<IllegalArgumentException> { fn.callBy(mapOf(instance to Generic<String>())) }
            assertEquals(if (jvm) emptyList() else listOf("child", "base", "left"), classes.reads)
        }
    }

    @Test fun aCallerResolvesTheMethodBeforeClassVariablesButOnlyAtItsFirstUse() {
        for (optional in listOf(false, true)) for (jvm in listOf(false, true)) {
            val classes = HeaderClasses()
            val fn = classes.combined(jvm, optional)
            val (instance, value) = fn.parameters
            val entries = mapOf(instance to Generic<String>(), value to null)
            val observed = object : Map<KParameter, Any?> by entries {
                override fun containsKey(key: KParameter): Boolean {
                    classes.reads.add("key${key.index}")
                    return entries.containsKey(key)
                }
            }
            assertEquals(17, fn.callBy(observed))
            val keys = listOf("key0", "key1")
            val caller = if (jvm) emptyList() else listOf("left", "child", "base")
            assertEquals(if (optional) caller + keys else keys + caller, classes.reads)
            assertEquals(17, fn.call(Generic<String>(), null))
            assertEquals(2 + caller.size, classes.reads.size)
        }
    }

    @Test fun wrongArityStillResolvesTheCallerWhileNestedClassVariablesStayCold() {
        val classes = HeaderClasses()
        val method = classes.combined()
        assertFailsWith<IllegalArgumentException> { method.call() }
        assertEquals(listOf("left", "child", "base"), classes.reads)
        val nested = HeaderClasses()
        assertFailsWith<IllegalArgumentException> { nested.classVariable(nested = true).call() }
        assertTrue(nested.reads.isEmpty())
    }

    private fun HeaderClasses.classVariable(
        jvmDispatch: Boolean = false, nested: Boolean = false,
    ): GeneratedFunction {
        val key = Generic<String>::copy
        val builder = MetadataBuilder(jvmDispatch)
        with(builder) {
            declare(Generic::class, "T", KVariance.INVARIANT)
            bounds(0, classType(child, false, false))
            val use = parameterType(0, false)
            val value = if (nested) classType(List::class, false, true, KTypeProjection.invariant(use)) else use
            addPlain(key, FUNCTION_PUBLIC, value, typeOf<Generic<*>>(), value) { args -> args[1] }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("value", PARAMETER_VALUE)
        }
        return builder.build().functions.getValue(key)
    }

    @Test fun resultComparisonKeepsNativeIdentityAndHashingInBothDirections() {
        val native = Generic<String>().native()
        for (compare in listOf<(KType) -> Unit>(
            { assertEquals(native, it) },
            { assertEquals(it, native) },
            { assertEquals(native.hashCode(), it.hashCode()) },
            { assertEquals(native.toString(), it.toString()) },
        )) {
            val classes = HeaderClasses()
            val method = classes.classVariable()
            val result = method.returnType
            assertSame(result, method.returnType)
            assertFalse(result.isMarkedNullable)
            assertTrue(result.arguments.isEmpty())
            assertEquals(result, result)
            assertTrue(classes.reads.isEmpty())
            compare(result)
            assertEquals(listOf("child", "base"), classes.reads)
        }
    }

    @Test fun onlyTheClassVariableClassifierResolvesItsBound() {
        for (jvm in listOf(false, true)) {
            val classes = HeaderClasses()
            val method = classes.classVariable(jvm, nested = true)
            val result = method.returnType
            assertEquals(List::class, indexedClassifier(result))
            val nested = result.arguments.single().type!!
            assertFalse(nested.isMarkedNullable)
            assertTrue(classes.reads.isEmpty())
            val variable = assertIs<KTypeParameter>(indexedClassifier(nested))
            val expected = if (jvm) emptyList() else listOf("child", "base")
            assertEquals(expected, classes.reads)
            assertEquals("T", variable.name)
            assertEquals(classes.child, variable.upperBounds.single().classifier)
            assertEquals(KVariance.INVARIANT, variable.variance)
            assertFalse(variable.isReified)
            assertEquals(method.parameters.last().type, result)
            assertEquals(method.signature.arguments.last().type, result)
            assertEquals(expected, classes.reads)
        }
    }

    @Test fun comparingTwoReadsOfAValueParameterResolvesOnlyItsOwnClassifier() {
        val classes = HeaderClasses()
        val method = classes.classVariable()
        val key = method.parameters.last()
        val first = key.type
        val second = key.type
        assertEquals(first, first)
        assertTrue(classes.reads.isEmpty())
        assertEquals(first, second)
        assertEquals(listOf("child", "base"), classes.reads)
    }

    @Test fun anExternalClassifierIsReadOnceWithoutReadingAnyOtherTypeProperty() {
        var reads = 0
        val external = object : KType by typeOf<String>() {
            override val classifier: KClassifier? get() { ++reads; return null }
            override val arguments: List<KTypeProjection> get() = error("arguments")
        }
        assertNull(indexedClassifier(external))
        assertEquals(1, reads)
    }
}
