package io.heapy.reflekt

import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.invocation.ParameterMetadata
import io.heapy.reflekt.invocation.ErasedParameter
import io.heapy.reflekt.metadata.*
import io.heapy.reflekt.model.*
import io.heapy.reflekt.types.*
import kotlin.reflect.*
import kotlin.test.*

private data class Compact(val id: Int)

private class GenericOwner<out T>(val item: T)

private annotation class Tag(val name: String = "default")

private fun firstRow() = 1
private fun inputRow(value: Int) = value
private fun middleRow() = 2
private fun lastRow() = 3

private class HashCallback(private var callback: (() -> Unit)?) : KFunction<Int> by ::firstRow {
    override fun hashCode(): Int {
        val once = callback
        callback = null
        once?.invoke()
        return 17
    }
}

class MetadataAssemblyTest {
    private fun MetadataBuilder.row(reference: KFunction<Int>, value: Int) =
        addPlain(reference, FUNCTION_PUBLIC, typeOf<Int>(), null, null) { value }

    @Test fun parameterCaptureCannotBeMovedOntoANestedDeclaration() {
        val builder = MetadataBuilder()
        builder.addPlain(::inputRow, FUNCTION_PUBLIC, typeOf<Int>(), typeOf<Int>(), null) { it.single() }
        val rows = object : AbstractList<Annotation>() {
            var attempts = 0
            override val size: Int get() {
                if (++attempts == 1) builder.row(::middleRow, 2)
                return 0
            }
            override fun get(index: Int): Annotation = error("No annotations")
        }
        assertFailsWith<IllegalStateException> { builder.parameter("value", PARAMETER_VALUE, rows) }
        builder.parameter("value", PARAMETER_VALUE, rows)
        builder.row(::lastRow, 3)
        val methods = builder.build().functions
        assertEquals(listOf(::inputRow, ::lastRow), methods.keys.toList())
        assertEquals(42, methods.getValue(::inputRow).call(42))
        assertEquals(3, methods.getValue(::lastRow).call())
    }

    @Test fun reentrantAddFromHashCannotPublishACompleteTableWithAMissingRow() {
        var attempts = 0
        val owner = TypeEntry(Compact::class, emptyList(), emptyList(), null, 0, null) { table ->
            val attempt = ++attempts
            table.complete(COMPLETE_FUNCTIONS)
            table.row(HashCallback { if (attempt == 1) table.row(::middleRow, 2) }, attempt * 10 + 1)
            if (attempt > 1) table.row(::middleRow, 2)
            table.row(::lastRow, 3)
        }
        assertFailsWith<IllegalStateException> {
            val partial = owner.details
            fail("Published ${partial.functions.values.map { it.name }} with complete=${partial.knowsFunctions}")
        }
        val published = owner.details
        assertTrue(published.knowsFunctions)
        assertEquals(listOf("firstRow", "middleRow", "lastRow"), published.functions.values.map { it.name })
        assertEquals(listOf(21, 2, 3), published.functions.values.map { it.call() })
        assertSame(published, owner.details)
        assertEquals(2, attempts)
    }

    @Test fun caughtReentryCannotReplaceTheActiveRowOrAttachLateMetadata() {
        var calls = 0
        val table = buildMetadata {
            row(HashCallback {
                calls++
                assertFailsWith<IllegalStateException> { row(::middleRow, 2) }
                assertFailsWith<IllegalStateException> { delegate { "late" } }
            }, 1)
            row(::lastRow, 3)
        }
        assertEquals(1, calls)
        assertEquals(listOf(1, 3), table.functions.values.map { it.call() })
        assertTrue(table.functions.values.all { it.delegate == null })
    }

    @Test fun aHashCallbackCannotAttachGenericParametersToTheNextCallable() {
        val table = buildMetadata {
            declare(GenericOwner::class, "U", KVariance.OUT)
            row(HashCallback {
                assertFailsWith<IllegalStateException> { bounds(0, typeOf<Int>()) }
                assertFailsWith<IllegalStateException> { declare(::lastRow, "T", KVariance.INVARIANT) }
            }, 1)
            row(::lastRow, 3)
            bounds(0, typeOf<CharSequence>())
        }
        assertEquals(listOf(typeOf<CharSequence>()), table.typeParameters?.single()?.upperBounds)
        assertEquals(emptyList(), table.functions.getValue(::lastRow).typeParameters)
    }

    @Test fun hashFailureKeepsTheOriginalExceptionAndPendingRowForRetry() {
        val failure = IllegalArgumentException("hash failed")
        val builder = MetadataBuilder()
        builder.row(HashCallback { throw failure }, 1)
        assertSame(failure, assertFailsWith<IllegalArgumentException> { builder.row(::middleRow, 2) })
        builder.row(::lastRow, 3)
        assertEquals(listOf(1, 3), builder.build().functions.values.map { it.call() })
    }

    @Test fun compactClassStoresBothDirectAndTransitiveAncestry() {
        val data = buildMetadata { plainClass(Compact::class) }
        assertEquals(typeOf<Compact>(), data.starProjectedType)
        assertEquals(listOf(Any::class), data.superclasses)
        assertNull(data.inheritedClasses)
        assertSame(data.superclasses, data.allSuperclasses)
        assertEquals(listOf(typeOf<Any>()), data.supertypes)
        assertNull(data.inheritedTypes)
        assertSame(data.supertypes, data.allSupertypes)
        assertEquals(emptyList(), data.annotations)
        assertEquals(emptyList(), data.typeParameters)
        assertEquals(emptyList(), data.sealedSubclasses)
        assertEquals(emptyList(), data.nestedClasses)
        assertNull(data.companionObject)
        assertTrue(data.knowsCompanion)
    }

    @Test fun anInheritedAnyBodyInvokesTheActualOverrideThroughBothRoutes() {
        val a = Compact(42)
        val b = Compact(43)
        val data = buildMetadata {
            addAnyMethod(Compact::class, "equals", FUNCTION_OPERATOR)
            addAnyMethod(Compact::class, "toString", FUNCTION_FINAL)
            addAnyMethod(Compact::class, "hashCode", FUNCTION_FINAL)
        }.linkShared()
        val byName = data.functions.values.associateBy { it.name }
        val equals = byName.getValue("equals")
        val binary = assertIs<Function2<Compact, Any?, *>>(equals.reference)
        for (other in listOf(a, a.copy(), b, "other", null)) {
            assertEquals(a.equals(other), equals.call(a, other))
            assertEquals(a.equals(other), binary(a, other))
        }
        for ((name, value) in listOf("toString" to a.toString(), "hashCode" to a.hashCode())) {
            val method = byName.getValue(name)
            assertEquals(value, method.call(a))
            assertEquals(value, assertIs<Function1<Compact, *>>(method.reference)(a))
        }
        assertFailsWith<IllegalStateException> {
            buildMetadata { addAnyMethod(Compact::class, "unknown", 0) }
        }
        assertFailsWith<IllegalStateException> {
            buildMetadata { inherited("unknown", typeOf<(Compact) -> Unit>(), 0) }
        }
    }

    @Test fun constructorSharesClassParametersWhileAnOrdinaryPropertyHasNone() {
        val ctor: KFunction1<String, GenericOwner<String>> = ::GenericOwner
        val data = buildMetadata {
            declare(GenericOwner::class, "T", KVariance.OUT)
            bounds(0, typeOf<CharSequence>())
            val input = parameterType(0, false)
            val owner = classType(GenericOwner::class, false, false, KTypeProjection.invariant(input))
            addPlain(ctor, FUNCTION_CONSTRUCTOR, owner, input, null) { GenericOwner(it[0]) }
            addPlain(GenericOwner<String>::item, 0, input, owner, null) { (it[0] as GenericOwner<*>).item }
        }
        val argument = assertNotNull(data.typeParameters).single()
        val constructor = data.functions.getValue(ctor)
        assertSame(argument, constructor.typeParameters.single())
        assertSame(argument, constructor.returnType.arguments.single().type?.classifier)
        assertEquals(emptyList(), data.functions.getValue(GenericOwner<String>::item).typeParameters)
    }

    @Test fun boundsAndProjectionsUseTheExactDeclaredSlot() {
        val builder = MetadataBuilder()
        builder.declare(GenericOwner::class, "T", KVariance.OUT)
        builder.bounds(0, typeOf<CharSequence>())
        val ref = builder.parameterType(0, false)
        val optional = builder.parameterType(0, true)
        val argument = builder.projection(KVariance.OUT, optional)
        val owner = builder.classType(GenericOwner::class, true, false, argument)
        val table = builder.build()
        val declared = assertNotNull(table.typeParameters).single()
        assertEquals(listOf(typeOf<CharSequence>()), declared.upperBounds)
        assertSame(declared, ref.classifier)
        assertSame(declared, optional.classifier)
        assertFalse(ref.isMarkedNullable)
        assertTrue(optional.isMarkedNullable)
        assertTrue(owner.isMarkedNullable)
        assertEquals(GenericOwner::class, owner.classifier)
        assertEquals(KTypeProjection.covariant(optional), owner.arguments.single())
        assertFailsWith<IllegalStateException> { builder.bounds(0, typeOf<Any>()) }
        assertEquals(listOf(typeOf<CharSequence>()), declared.upperBounds)
    }

    @Test fun annotationNamesDropOnlyEmptySegmentsAndDefaultsStayLazy() {
        var calls = 0
        val builder = MetadataBuilder()
        assertFailsWith<IllegalStateException> { builder.annotationType(Tag::class, "") }
        builder.annotationDefaults { name -> calls++; Tag().name + ":" + name }
        builder.addPlain(Compact::id, FUNCTION_FINAL, typeOf<Int>(), typeOf<Compact>(), null) { (it[0] as Compact).id }
        builder.plainParameter(null, PARAMETER_INSTANCE)
        builder.annotationType(null, "unresolved")
        builder.annotationType(Tag::class, "\nfirst\r\n\rsecond\n")
        builder.annotationType(Deprecated::class, "only\r\n")
        val data = builder.build()
        val types = assertNotNull(data.annotationTypes)[Compact::id]!!
        assertEquals(2, types.size)
        assertEquals(listOf("first", "second"), types[Tag::class])
        assertEquals(listOf("only"), types[Deprecated::class])
        assertEquals(emptyList(), "\r\n".qualifiedNames())
        assertEquals(0, calls)
        assertEquals("default:name", assertNotNull(data.annotationDefaults)("name"))
        assertEquals(1, calls)
    }

    @Test fun erasedParameterIsKeptWhenOnlyOneJvmPathNeedsASeparateCheck() {
        for (direct in listOf(null, CharSequence::class)) for (defaults in listOf(null, Any::class)) {
            val data = buildMetadata {
                add(Compact::id, typeOf<(Compact) -> Int>(), FUNCTION_DECLARED, emptyList()) { 42 }
                erasedParameter(null, PARAMETER_INSTANCE, listOf(Tag()), direct, defaults)
            }
            val slot = assertIs<ParameterMetadata>(data.functions.values.single().parameters.single())
            assertEquals(typeOf<Compact>(), slot.type)
            assertEquals(listOf<Annotation>(Tag()), slot.annotations)
            if (direct == null && defaults == null) {
                assertFalse(slot is ErasedParameter)
            } else {
                val erased = assertIs<ErasedParameter>(slot)
                assertEquals(direct?.java, erased.direct)
                assertEquals(defaults?.java, erased.defaults)
            }
        }
    }

    @Test fun aPublishedParameterCannotAcquireALateBoundEvenBeforeItsFirstRead() {
        val builder = MetadataBuilder()
        builder.declare(GenericOwner::class, "T", KVariance.OUT)
        val parameter = assertNotNull(builder.build().typeParameters).single()
        assertFailsWith<IllegalStateException> { builder.bounds(0, typeOf<CharSequence>()) }
        assertEquals(listOf(typeOf<Any?>()), parameter.upperBounds)
    }

    @Test fun parameterRegistrationRejectsStarProjectedCallableSlotsBeforePublishing() {
        val builder = MetadataBuilder()
        builder.add(Compact::id, typeOf<Function1<*, Int>>(), FUNCTION_FINAL, emptyList()) { 42 }
        assertFailsWith<IllegalArgumentException> { builder.plainParameter(null, PARAMETER_INSTANCE) }
        assertEquals(emptyList(), builder.build().functions.values.single().parameters)
        assertEquals(emptyList(), "".qualifiedNames())
    }
}
