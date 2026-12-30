package io.heapy.reflekt

import io.heapy.reflekt.access.readMember
import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.model.*
import kotlin.jvm.internal.Reflection
import kotlin.reflect.*
import kotlin.test.*

class CallerHeadersTest {
    @Test fun propertyAnnotationsDoNotSelectTheGetterCaller() {
        val classes = HeaderClasses()
        val builder = MetadataBuilder(true)
        val flags = FUNCTION_CALL_HEADERS or FUNCTION_METHOD_ANNOTATIONS
        val property = builder.deferredAnnotations(false, false) {
            classes.reads += "property"
            listOf(Deprecated("property"))
        }
        builder.add(Target::item, Reflection.typeOf(Function1::class.java,
            KTypeProjection.invariant(typeOf<Target>()), KTypeProjection.invariant(classes.token(HeaderCases.Right::class))),
            flags, property) { null }
        builder.getterAnnotations(listOf(Deprecated("getter")))
        builder.plainParameter(null, PARAMETER_INSTANCE)
        val fn = builder.build().functions.getValue(Target::item)
        assertEquals(Deprecated("property"), fn.annotations.single())
        assertEquals(listOf("property"), classes.reads)
        assertEquals(Deprecated("getter"), readMember(Target::item, fn).annotations.single())
        assertEquals(listOf("property", "right"), classes.reads)
    }

    private class Target(val input: Any?) {
        fun convert(value: Any?) = value
        var item: Any? = null
    }

    private fun HeaderClasses.token(type: KClass<*>): KType = Reflection.typeOf(loadClass(type.java.name))

    private fun HeaderClasses.method(
        bits: Int = FUNCTION_CALL_HEADERS, optional: Int = 0, annotated: Boolean = false,
    ): GeneratedFunction {
        val builder = MetadataBuilder()
        val input = if (optional and PARAMETER_INLINE_DEFAULT != 0) HeaderCases.Code::class else HeaderCases.Left::class
        val signature = Reflection.typeOf(Function2::class.java,
            KTypeProjection.invariant(token(HeaderCases.Root::class)),
            KTypeProjection.invariant(token(input)),
            KTypeProjection.invariant(token(HeaderCases.Right::class)),
        )
        fun marker(label: String) = builder.deferredAnnotations(false, false) {
            reads += label
            listOf(Deprecated(label))
        }
        builder.add(Target::convert, signature, bits, if (annotated) marker("method") else emptyList()) { it[1] }
        builder.plainParameter(null, PARAMETER_INSTANCE)
        builder.parameter("value", PARAMETER_VALUE or optional, if (annotated) marker("input") else emptyList())
        return builder.build().functions.getValue(Target::convert)
    }

    @Test fun physicalInputsReadTheCallerBeforeTheirAnnotationsAndSkipTheInstance() {
        for (annotated in listOf(false, true)) {
            val loader = HeaderClasses()
            val method = loader.method(annotated = annotated)
            assertTrue(method.parameters.first().annotations.isEmpty())
            assertTrue(loader.reads.isEmpty())
            val bound = BoundFunction(method, Target(null))
            val expected = if (annotated) listOf(Deprecated("input")) else emptyList()
            assertEquals(expected, bound.parameters.single().annotations)
            assertEquals(expected, method.parameters.last().annotations)
            assertEquals(if (annotated) listOf("left", "right", "input") else listOf("left", "right"), loader.reads)
        }
    }

    @Test fun staticLookupPrecedesValueAdaptationAndParameterMaterialization() {
        val bits = FUNCTION_CALL_HEADERS or FUNCTION_METHOD_ANNOTATIONS or FUNCTION_CALL_ANNOTATIONS
        val expected = listOf("method", "left", "right")
        val method = HeaderClasses()
        assertEquals(Deprecated("method"), method.method(bits, annotated = true).annotations.single())
        assertEquals(expected, method.reads)
        val parameter = HeaderClasses()
        val fn = parameter.method(bits, annotated = true)
        assertEquals(Deprecated("input"), fn.parameters.last().annotations.single())
        assertEquals(expected + "input", parameter.reads)
        val defaults = HeaderClasses()
        val named = defaults.method(bits, PARAMETER_OPTIONAL, annotated = true)
        assertFailsWith<IllegalStateException> { named.callBy(defaults.reject()) }
        assertEquals(listOf("left", "method", "right", "contains"), defaults.reads)
    }

    private fun HeaderClasses.adapter(nested: Boolean = false): CallerHeaders {
        val code = token(HeaderCases.Code::class)
        val element = if (nested) Reflection.typeOf(List::class.java, KTypeProjection.invariant(code)) else code
        val signature = Reflection.typeOf(Function3::class.java,
            KTypeProjection.invariant(token(HeaderCases.Left::class)),
            KTypeProjection.invariant(element),
            KTypeProjection.invariant(token(HeaderCases.Right::class)),
            KTypeProjection.invariant(token(HeaderCases.Remote::class)),
        )
        return CallerHeaders(signature, constructor = false, instance = false, jvmDispatch = true)
    }

    @Test fun theFirstValueClassSelectsTheReturnBoxerBeforeTrailingParameters() {
        val caller = HeaderClasses()
        caller.adapter().read()
        assertEquals(listOf("left", "nested", "remote", "right"), caller.reads)
        val declared = HeaderClasses()
        declared.adapter().describe()
        assertEquals(listOf("left", "nested", "right", "remote"), declared.reads)
        val nested = HeaderClasses()
        val adapter = nested.adapter(nested = true)
        adapter.read()
        assertEquals(listOf("left", "right", "remote"), nested.reads)
        adapter.describe()
        assertEquals(listOf("left", "right", "remote", "nested"), nested.reads)
    }

    @Test fun matchingPositionalArityStillResolvesCallerMetadata() {
        for ((flags, expected) in listOf(
            FUNCTION_CALL_ANNOTATIONS to listOf("method"),
            FUNCTION_CALL_HEADERS to listOf("left", "right"),
            (FUNCTION_CALL_ANNOTATIONS or FUNCTION_CALL_HEADERS) to listOf("method", "left", "right"),
        )) {
            val loader = HeaderClasses()
            val method = loader.method(flags, annotated = true)
            assertTrue(loader.reads.isEmpty())
            assertNull(method.call(Target(null), null))
            assertEquals(expected, loader.reads)
        }
    }

    @Test fun methodMetadataControlsLookupEvenWithNoRuntimeAnnotations() {
        for (bits in listOf(0, FUNCTION_CALL_HEADERS, FUNCTION_CALL_HEADERS or FUNCTION_METHOD_ANNOTATIONS)) {
            val loader = HeaderClasses()
            val method = loader.method(bits)
            assertTrue(method.annotations.isEmpty())
            assertEquals(if (bits and FUNCTION_METHOD_ANNOTATIONS == 0) emptyList() else listOf("left", "right"), loader.reads)
            assertFailsWith<IllegalArgumentException> { method.call() }
            assertEquals(if (bits == 0) emptyList() else listOf("left", "right"), loader.reads)
        }
        val loader = HeaderClasses()
        val annotated = loader.method(FUNCTION_CALL_HEADERS or FUNCTION_METHOD_ANNOTATIONS, annotated = true)
        assertEquals(Deprecated("method"), annotated.annotations.single())
        assertEquals(listOf("left", "right", "method"), loader.reads)
    }

    private fun HeaderClasses.reject(): Map<KParameter, Any?> = object : Map<KParameter, Any?> by emptyMap() {
        override fun containsKey(key: KParameter): Boolean {
            reads += "contains"
            error("stop")
        }
    }

    @Test fun namedCallsPrepareOrdinaryDefaultsBeforeLookingUpKeys() {
        for (optional in listOf(0, PARAMETER_OPTIONAL, PARAMETER_OPTIONAL or PARAMETER_INLINE_DEFAULT)) {
            val loader = HeaderClasses()
            val method = loader.method(optional = optional)
            assertFailsWith<IllegalStateException> { method.callBy(loader.reject()) }
            val expected = when (optional) {
                0 -> listOf("contains")
                PARAMETER_OPTIONAL -> listOf("left", "right", "contains")
                else -> listOf("nested", "contains")
            }
            assertEquals(expected, loader.reads)
            assertFailsWith<IllegalArgumentException> { method.callBy(emptyMap()) }
            val remaining = when (optional) {
                0 -> listOf("left", "right")
                PARAMETER_OPTIONAL -> emptyList()
                else -> listOf("right")
            }
            assertEquals(expected + remaining, loader.reads)
        }
        val loader = HeaderClasses()
        val bound = BoundFunction(loader.method(), Target(null))
        assertNull(bound.callBy(mapOf(bound.parameters.single() to null)))
        assertEquals(listOf("left", "right"), loader.reads)
    }

    @Test fun omittedInstanceArgumentsReadTheMethodAfterTheCallerIncludingOrdinaryDefaults() {
        for (inline in listOf(false, true)) for (supplied in listOf(false, true)) {
            val loader = HeaderClasses()
            val optional = if (inline) PARAMETER_OPTIONAL or PARAMETER_INLINE_DEFAULT else PARAMETER_OPTIONAL
            val method = loader.method(FUNCTION_CALL_HEADERS or FUNCTION_METHOD_ANNOTATIONS, optional, annotated = true)
            val bound = BoundFunction(method, Target(null))
            val args = if (supplied) mapOf(bound.parameters.single() to null) else emptyMap()
            val result = bound.callBy(args)
            if (supplied) assertNull(result) else assertTrue(isOmitted(result))
            val expected = listOf(if (inline) "nested" else "left", "right")
            assertEquals(if (supplied) expected else expected + "method", loader.reads)
        }
    }

    private fun HeaderClasses.constructor(jvm: Boolean, separate: Boolean): GeneratedFunction {
        val write: (MetadataBuilder) -> Unit = { table ->
            table.declare(child, "T", KVariance.INVARIANT)
            table.bounds(0, token(HeaderCases.Left::class), token(HeaderCases.Base::class))
            table.addPlain(::Target, FUNCTION_CALL_HEADERS or FUNCTION_CONSTRUCTOR, token(HeaderCases.Right::class),
                table.parameterType(0, true), null) { Target(it[0]) }
            table.plainParameter("input", PARAMETER_VALUE)
            table.complete(COMPLETE_CONSTRUCTORS)
        }
        val entry = TypeEntry(child, emptyList(), emptyList(), null, if (jvm) CLASS_JVM_MEMBER_DISPATCH else 0,
            if (separate) write else null, if (separate) ({ error("members") }) else write)
        return entry.constructorDetails.functions.getValue(::Target)
    }

    @Test fun onlyABoundGetterIncludesThePropertyInItsDescriptorScanAfterTheCaller() {
        for (annotated in listOf(false, true)) for (bound in listOf(false, true)) {
            val loader = HeaderClasses()
            val builder = MetadataBuilder(true)
            val signature = Reflection.typeOf(Function1::class.java,
                KTypeProjection.invariant(typeOf<Target>()),
                KTypeProjection.invariant(loader.token(HeaderCases.Right::class)))
            val bits = FUNCTION_CALL_HEADERS or if (annotated) FUNCTION_METHOD_ANNOTATIONS else 0
            val property = builder.deferredAnnotations(false, false) {
                loader.reads += "property"
                listOf(Deprecated("property"))
            }
            builder.add(Target::item, signature, bits, property) { (it[0] as Target).item }
            builder.getterAnnotations(builder.deferredAnnotations(false, false) {
                loader.reads += "getter"
                listOf(Deprecated("getter"))
            })
            builder.plainParameter(null, PARAMETER_INSTANCE)
            val read = builder.build().functions.getValue(Target::item)
            val receiver = Target(null)
            val getter = if (bound) readMember(receiver::item, BoundFunction(read, receiver))
                else readMember(Target::item, read)
            assertTrue(loader.reads.isEmpty())
            repeat(2) { assertEquals(Deprecated("getter"), getter.annotations.single()) }
            val getterReads = if (annotated) listOf("right", "getter") else listOf("getter")
            assertEquals(if (bound) getterReads + "property" else getterReads, loader.reads)
            assertEquals(Deprecated("property"), read.annotations.single())
            assertEquals(getterReads + "property", loader.reads)
        }
    }

    @Test fun describingAMissingConstructorArgumentSkipsItsResultHeader() {
        for (jvm in listOf(false, true)) {
            val loader = HeaderClasses()
            val table = MetadataBuilder(jvm)
            table.addPlain(::Target, FUNCTION_CALL_HEADERS or FUNCTION_CONSTRUCTOR,
                loader.token(HeaderCases.Right::class), loader.token(HeaderCases.Left::class), null) { Target(it[0]) }
            table.plainParameter("input", PARAMETER_VALUE)
            val constructor = table.build().functions.getValue(::Target)
            assertFailsWith<IllegalArgumentException> { constructor.callBy(emptyMap()) }
            assertEquals(listOf("left"), loader.reads)
        }
    }

    @Test fun constructorsReadOnlyTheConcreteErasedBoundAtTheVersionSpecificBoundary() {
        for (jvm in listOf(false, true)) for (separate in listOf(false, true)) {
            val loader = HeaderClasses()
            val constructor = loader.constructor(jvm, separate)
            val parameter = constructor.parameters.single()
            assertTrue(loader.reads.isEmpty())
            assertTrue(constructor.annotations.isEmpty())
            assertEquals(if (jvm) emptyList() else listOf("base"), loader.reads)
            assertTrue(parameter.annotations.isEmpty())
            assertEquals(listOf("base"), loader.reads)
            val rejected = HeaderClasses()
            val cold = rejected.constructor(jvm, separate)
            assertFailsWith<IllegalStateException> { cold.callBy(rejected.reject()) }
            assertEquals(if (jvm) listOf("contains") else listOf("base", "contains"), rejected.reads)
        }
    }

    @Test fun implicitSetterParameterDoesNotResolveTheJvmCaller() {
        for (name in listOf(null, "value")) {
            val loader = HeaderClasses()
            val builder = MetadataBuilder()
            builder.addPlain(Target::item, FUNCTION_SETTER or FUNCTION_CALL_HEADERS, typeOf<Unit>(),
                typeOf<Target>(), loader.token(HeaderCases.Left::class)) { Unit }
            builder.plainParameter(null, PARAMETER_INSTANCE)
            builder.plainParameter(name, PARAMETER_VALUE)
            val setter = builder.build().setters.getValue(Target::item)
            assertTrue(setter.parameters.last().annotations.isEmpty())
            assertEquals(if (name == null) emptyList() else listOf("left"), loader.reads)
            assertEquals(Unit, setter.call(Target(null), null))
            assertEquals(listOf("left"), loader.reads)
        }
    }
}
