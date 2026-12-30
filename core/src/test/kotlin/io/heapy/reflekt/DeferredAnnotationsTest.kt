package io.heapy.reflekt

import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.index.orderedAnnotationDefaults
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.model.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.reflect.*
import kotlin.test.*

class DeferredAnnotationsTest {
    @Test fun aSinglePhysicalArgumentReusesItsDeferredReaderAndPublishedSnapshot() {
        val builder = MetadataBuilder()
        var loads = 0
        val notes = builder.deferredAnnotations(false, false) { loads++; listOf(Note("input")) }
        builder.addPlain(Target::markedInput, FUNCTION_PUBLIC, typeOf<Int>(), typeOf<Target>(), typeOf<Int>()) { it[1] }
        builder.plainParameter(null, PARAMETER_INSTANCE)
        builder.parameter("input", PARAMETER_VALUE, notes)
        val fn = builder.build().functions.getValue(Target::markedInput)
        val key = fn.parameters.last()
        assertSame(notes, key.annotationTable())
        assertEquals(0, loads)
        assertEquals(Note("input"), key.annotations.single())
        assertSame(DeferredAnnotations.materialize(notes), key.annotations)
        assertEquals(1, loads)
    }

    @Test fun aBatchedReadExposesThePublishedListAndPreservesAnAbsentNativeTable() {
        val builder = MetadataBuilder()
        var reads = 0
        val notes = builder.deferredAnnotations(false, false) { reads++; listOf(Note("value")) }
        builder.add(Batch::other, typeOf<(Batch, String, Int) -> String>(), FUNCTION_PUBLIC, emptyList()) { "" }
        builder.plainParameter(null, PARAMETER_INSTANCE)
        builder.parameter("value", PARAMETER_VALUE, notes)
        builder.parameter("count", PARAMETER_VALUE, null)
        val fn = builder.build().functions.getValue(Batch::other)
        val (_, value, count) = fn.parameters
        assertNull(count.annotationTable())
        assertEquals(0, reads)
        val snapshot = value.annotations
        assertSame(DeferredAnnotations.materialize(notes), snapshot)
        assertEquals(Note("value"), snapshot.single())
        assertEquals(1, reads)
    }

    @Test fun anOpaqueFunctionCanPublishAnnotationsWithoutAJvmDescriptor() {
        val key = object : KFunction<Int> by Target::markedInput {}
        val builder = MetadataBuilder()
        val rows = builder.deferredAnnotations(true, false) { listOf(Note("custom")) }
        builder.add(key, typeOf<(Target, Int) -> Int>(), FUNCTION_PUBLIC, rows) { it[1] }
        builder.plainParameter(null, PARAMETER_INSTANCE)
        builder.plainParameter("input", PARAMETER_VALUE)
        val method = builder.build().functions.getValue(key)
        assertEquals(Note("custom"), method.annotations.single())
        assertEquals(7, method.call(Target(), 7))
    }

    private annotation class Note(val value: String)

    private annotation class Elements(val right: String, val extra: Int, val left: Boolean)

    @Test fun groupedSearchTakesASnapshotBeforeAnAdjacentReaderCanChangeTheSource() {
        val builder = MetadataBuilder()
        val source = mutableListOf(Note("first"), Note("second"))
        val rows: List<Any?> = builder.deferredAnnotations(true, false) { source }
        builder.deferredAnnotations(true, false) {
            source.clear()
            emptyList()
        }
        builder.build()
        assertFalse("first" in rows)
        assertEquals(2, source.size)
        assertEquals(1, rows.indexOf(Note("second")))
        assertTrue(source.isEmpty())
        assertEquals(listOf<Any?>(Note("first"), Note("second")), rows)
    }

    @Test fun contiguousDefaultReadsRespectTheVmAndPreserveMissingValues() {
        val order = Elements::class.java.declaredMethods.map { it.name }
        val calls = mutableListOf<String>()
        val first = Any()
        val lookup = orderedAnnotationDefaults(Elements::class) { name ->
            calls += name
            when (name) {
                "right" -> first
                "left" -> false
                else -> null
            }
        }
        assertEquals(order, calls)
        assertSame(first, lookup("right"))
        assertNull(lookup("extra"))
        assertEquals(false, lookup("left"))
        assertNull(lookup("removed"))
        assertEquals(order, calls)
        calls.clear()
        val failure = ExceptionInInitializerError("first")
        val thrown = assertFailsWith<ExceptionInInitializerError> {
            orderedAnnotationDefaults(Elements::class) { calls += it; throw failure }
        }
        assertSame(failure, thrown)
        assertEquals(order.take(1), calls)
    }

    @Test fun fieldReadsAreOnlyTriggeredByDescriptorsAndStopAtTheFirstFailure() {
        val builder = MetadataBuilder()
        val calls = mutableListOf<String>()
        val failure = ExceptionInInitializerError("hidden field")
        val method = builder.deferredAnnotations(false, false) { calls += "method"; emptyList() }
        val peer = builder.deferredAnnotations(false, false) { calls += "peer"; listOf(Note("peer")) }
        val ctor = builder.deferredAnnotations(false, true) { calls += "constructor"; emptyList() }
        builder.fieldAnnotations { calls += "first"; throw failure }
        builder.fieldAnnotations { error("later field must stay cold") }
        builder.build()
        assertFailsWith<IllegalStateException> { builder.fieldAnnotations { emptyList() } }
        assertTrue(calls.isEmpty())
        assertTrue(method.isEmpty())
        assertTrue(ctor.isEmpty())
        assertEquals(listOf("method", "constructor"), calls)
        for (row in listOf(method, peer)) {
            val thrown = assertFailsWith<ExceptionInInitializerError> { DeferredAnnotations.materialize(row, true) }
            assertSame(failure, thrown)
        }
        assertEquals(listOf("method", "constructor", "peer", "first"), calls)
        assertEquals(Note("peer"), peer.single())
    }

    @Test fun listSearchOnlyMaterializesRowsForAnnotationKeys() {
        var loads = 0
        val annotations: List<Any?> = MetadataBuilder().deferredAnnotations(false, false) {
            ++loads
            listOf(Note("first"), Note("second"), Note("second"))
        }
        for (invalid in listOf(null, "first")) {
            assertFalse(invalid in annotations)
            assertEquals(-1, annotations.indexOf(invalid))
            assertEquals(-1, annotations.lastIndexOf(invalid))
        }
        assertEquals(0, loads)
        assertTrue(Note("first") in annotations)
        assertEquals(1, annotations.indexOf(Note("second")))
        assertEquals(2, annotations.lastIndexOf(Note("second")))
        assertFalse(Note("absent") in annotations)
        assertEquals(-1, annotations.indexOf(Note("absent")))
        assertEquals(-1, annotations.lastIndexOf(Note("absent")))
        assertEquals(1, loads)
    }

    private class Handlers {
        @Note("property") var text = ""
        var isReady = false
        fun update(value: Int) = value
        fun update(value: String) = value
    }

    private class Optional
    private class Partial {
        fun first() = Unit
        fun other(value: Optional) = value
        fun second() = Unit
    }

    @JvmDefaultWithCompatibility
    private interface Split {
        @Note("first") val first: String
        @Note("second") val second: String
        fun ping()
    }

    private interface Unified {
        @Note("first") val first: String
        @Note("second") val second: String
        fun ping()
    }

    @Test fun interfacePropertyMarkersShareOnlyTheirPhysicalJvmClass() {
        val split = Split::class.java
        val unified = Unified::class.java
        fun order(owner: Class<*>) = owner.declaredMethods.mapNotNull {
            when (it.name) {
                "getFirst\$annotations" -> "first"
                "getSecond\$annotations" -> "second"
                "ping" -> "method"
                else -> null
            }
        }
        val properties = order(Class.forName(split.name + "\$DefaultImpls", false, split.classLoader))
        assertEquals(setOf("first", "second"), properties.toSet())
        val combined = order(unified)
        assertEquals(setOf("method", "first", "second"), combined.toSet())
        for (together in listOf(false, true)) for (propertyFirst in listOf(false, true)) {
            val calls = mutableListOf<String>()
            val builder = MetadataBuilder()
            val owner = if (together) Unified::class else Split::class
            val first = if (together) Unified::first else Split::first
            val second = if (together) Unified::second else Split::second
            val method = if (together) Unified::ping else Split::ping
            fun add(key: KCallable<*>, label: String, result: KType) {
                val type = builder.classType(Function1::class, false, false,
                    KTypeProjection.invariant(builder.classType(owner, false, false)), KTypeProjection.invariant(result))
                val notes = builder.deferredAnnotations(true, false) { calls.add(label); listOf(Note(label)) }
                builder.add(key, type, FUNCTION_ABSTRACT, notes) { error("body") }
                builder.plainParameter(null, PARAMETER_INSTANCE)
            }
            add(second, "second", typeOf<String>())
            add(method, "method", typeOf<Unit>())
            add(first, "first", typeOf<String>())
            val rows = builder.build().functions
            assertTrue(calls.isEmpty())
            val initial = if (propertyFirst) first else method
            assertEquals(Note(if (propertyFirst) "first" else "method"), rows.getValue(initial).annotations.single())
            val expected = if (propertyFirst) properties else listOf("method")
            assertEquals(if (together) combined else expected, calls)
            assertEquals(Note("second"), rows.getValue(second).annotations.single())
            assertEquals(Note("method"), rows.getValue(method).annotations.single())
            val all = if (propertyFirst) properties + "method" else listOf("method") + properties
            assertEquals(if (together) combined else all, calls)
        }
    }

    @Test fun classAnnotationsStayIndependentOfMemberScansAndPublishOnlyAfterSuccess() {
        val builder = MetadataBuilder()
        val source = mutableListOf(Note("one"), Note("two"))
        var attempts = 0
        val failure = IllegalStateException("retry")
        builder.deferredClassAnnotations {
            if (++attempts == 1) throw failure
            source
        }
        val rows = builder.deferredAnnotations(true, false) { listOf(Note("member")) }
        builder.add(Handlers::text, typeOf<(Handlers) -> String>(), FUNCTION_PUBLIC, rows) { "" }
        builder.plainParameter(null, PARAMETER_INSTANCE)
        val table = builder.build()
        assertFailsWith<IllegalStateException> { builder.deferredClassAnnotations { emptyList() } }
        val method = table.functions.getValue(Handlers::text)
        assertEquals(Note("member"), method.annotations.single())
        assertEquals(0, attempts)
        assertSame(failure, assertFailsWith<IllegalStateException> { table.annotations })
        assertEquals("", method.call(Handlers()))
        assertEquals(1, attempts)
        val snapshot = assertNotNull(table.annotations)
        assertEquals(source, snapshot)
        source.clear()
        assertEquals(listOf<Annotation>(Note("one"), Note("two")), snapshot)
        assertSame(snapshot, table.annotations)
        assertEquals(2, attempts)
        assertNull(MetadataBuilder().build().annotations)
        assertEquals(emptyList(), MetadataBuilder().apply { deferredClassAnnotations { emptyList() } }.build().annotations)
    }

    @Test fun lazyListsRetainDuplicatePositionsAndRejectUnrelatedValues() {
        val builder = MetadataBuilder()
        val one = Note("one")
        val two = Note("two")
        val notes: List<Any?> = builder.deferredAnnotations(false, true) { listOf(one, two, one) }
        builder.build()
        assertTrue(Note("one") in notes)
        assertEquals(1, notes.indexOf(two))
        assertEquals(2, notes.lastIndexOf(one))
        for (absent in listOf(Note("missing"), "one", null)) {
            assertFalse(absent in notes)
            assertEquals(-1, notes.indexOf(absent))
            assertEquals(-1, notes.lastIndexOf(absent))
        }
    }

    @Test fun groupedReadersFollowJvmOrderForOverloadsAccessorsAndParameters() {
        val owner = Handlers::class.java
        val ordered = owner.declaredMethods.flatMap { method ->
            when (method.name) {
                "getText\$annotations" -> listOf("property")
                "getText" -> listOf("getter")
                "setText" -> listOf("setter", "value")
                "setReady" -> listOf("boolean", "flag")
                "update" -> listOf(if (method.parameterTypes.single() == Int::class.java) "int" else "string")
                else -> emptyList()
            }
        }
        assertEquals(8, ordered.size)
        for (reverse in listOf(false, true)) {
            val calls = mutableListOf<String>()
            val builder = MetadataBuilder()
            fun row(name: String, constructor: Boolean = false) =
                builder.deferredAnnotations(true, constructor) { calls.add(name); listOf(Note(name)) }
            val number = FunctionReferenceImpl(2, owner, "update", "update(I)I", 0)
            val string = FunctionReferenceImpl(2, owner, "update", "update(Ljava/lang/String;)Ljava/lang/String;", 0)
            val retired = FunctionReferenceImpl(1, owner, "retired", "retired()V", 0)
            val registrations = listOf<MetadataBuilder.() -> Unit>(
                { add(::Handlers, typeOf<() -> Handlers>(), FUNCTION_CONSTRUCTOR, row("constructor", true)) { Handlers() } },
                {
                    add(Handlers::text, typeOf<(Handlers) -> String>(), FUNCTION_PUBLIC, row("property")) { "" }
                    getterAnnotations(row("getter"))
                    plainParameter(null, PARAMETER_INSTANCE)
                },
                {
                    add(Handlers::text, typeOf<(Handlers, String) -> Unit>(), FUNCTION_SETTER, row("setter")) { }
                    plainParameter(null, PARAMETER_INSTANCE)
                    parameter("value", PARAMETER_VALUE, row("value"))
                },
                {
                    add(Handlers::isReady, typeOf<(Handlers, Boolean) -> Unit>(), FUNCTION_SETTER, row("boolean")) { }
                    plainParameter(null, PARAMETER_INSTANCE)
                    parameter("flag", PARAMETER_VALUE, row("flag"))
                },
                {
                    add(number, typeOf<(Handlers, Int) -> Int>(), FUNCTION_PUBLIC, row("int")) { it[1] }
                    plainParameter(null, PARAMETER_INSTANCE)
                    plainParameter("value", PARAMETER_VALUE)
                },
                {
                    add(string, typeOf<(Handlers, String) -> String>(), FUNCTION_PUBLIC, row("string")) { it[1] }
                    plainParameter(null, PARAMETER_INSTANCE)
                    plainParameter("value", PARAMETER_VALUE)
                },
                {
                    add(retired, typeOf<(Handlers) -> Unit>(), FUNCTION_PUBLIC, row("retired")) { }
                    plainParameter(null, PARAMETER_INSTANCE)
                },
            )
            for (register in if (reverse) registrations.reversed() else registrations) builder.register()
            builder.fieldAnnotations { calls += "z"; listOf(Note("hidden")) }
            builder.fieldAnnotations { calls += "a"; emptyList() }
            val table = builder.build()
            assertTrue(calls.isEmpty())
            assertEquals(Note("string"), table.functions.getValue(string).annotations.single())
            assertEquals(Note("property"), table.functions.getValue(Handlers::text).annotations.single())
            assertEquals(Note("flag"), table.setters.getValue(Handlers::isReady).slots.last().annotations.single())
            assertEquals(ordered + listOf("retired", "constructor", "z", "a"), calls)
        }
    }

    @Test fun aMissingUnrelatedSignatureKeepsTheGeneratedReadersAvailable() {
        val type = Partial::class.java
        val loader = object : ScopeClasses(type.classLoader, type.name) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name == Optional::class.java.name) throw ClassNotFoundException(name)
                return super.loadClass(name, resolve)
            }
        }
        val owner = loader.loadClass(type.name)
        assertFailsWith<NoClassDefFoundError> { owner.declaredMethods }
        val builder = MetadataBuilder()
        val calls = mutableListOf<String>()
        val references = listOf("second", "first").map { name ->
            val ref = FunctionReferenceImpl(1, owner, name, "$name()V", 0)
            val notes = builder.deferredAnnotations(true, false) { calls.add(name); listOf(Note(name)) }
            builder.add(ref, typeOf<(Partial) -> Unit>(), FUNCTION_PUBLIC, notes) { }
            builder.plainParameter(null, PARAMETER_INSTANCE)
            ref
        }
        val table = builder.build()
        assertTrue(calls.isEmpty())
        assertEquals(Note("first"), table.functions.getValue(references.last()).annotations.single())
        assertEquals(listOf("second", "first"), calls)
    }

    private class Batch(val first: String, val second: Int, val bare: Boolean) {
        fun read(first: String, second: Int, bare: Boolean) = if (bare) first else second.toString()
        fun other(value: String, count: Int) = value.repeat(count)
    }

    private fun batched(grouped: Boolean, constructor: Boolean, read: (String) -> Unit): GeneratedFunction {
        val builder = MetadataBuilder()
        val key = if (constructor) ::Batch else Batch::read
        val signature = if (constructor) typeOf<(String, Int, Boolean) -> Batch>()
            else typeOf<(Batch, String, Int, Boolean) -> String>()
        fun notes(label: String) = builder.deferredAnnotations(grouped, constructor) {
            read(label)
            listOf(Note(label))
        }
        builder.add(key, signature, if (constructor) FUNCTION_CONSTRUCTOR else FUNCTION_PUBLIC,
            notes("declaration")) { error("invoked") }
        if (!constructor) builder.plainParameter(null, PARAMETER_INSTANCE)
        builder.erasedParameter("first", PARAMETER_VALUE, notes("first"), CharSequence::class, Any::class)
        builder.parameter("second", PARAMETER_VALUE or PARAMETER_OPTIONAL, notes("second"))
        builder.plainParameter("bare", PARAMETER_VALUE)
        builder.add(Batch::other, typeOf<(Batch, String, Int) -> String>(), FUNCTION_PUBLIC, emptyList()) { "" }
        builder.plainParameter(null, PARAMETER_INSTANCE)
        builder.plainParameter("value", PARAMETER_VALUE)
        builder.plainParameter("count", PARAMETER_VALUE)
        val table = builder.build()
        assertTrue(table.functions.getValue(Batch::other).slots.last().annotations.isEmpty())
        return table.functions.getValue(key)
    }

    @Test fun physicalParameterReadsRespectJvmGroupsAndPreserveErasedSlots() {
        for (grouped in listOf(false, true)) for (constructor in listOf(false, true)) {
            val calls = mutableListOf<String>()
            val fn = batched(grouped, constructor) { calls.add(it) }
            val slots = fn.slots
            if (!constructor) assertTrue(slots.first().annotations.isEmpty())
            val (first, second, bare) = slots.takeLast(3)
            assertIs<ErasedParameter>(first)
            assertEquals(CharSequence::class.java, first.direct)
            assertEquals(Any::class.java, first.defaults)
            assertEquals(typeOf<String>(), first.type)
            assertEquals(if (constructor) 0 else 1, first.index)
            assertTrue(second.isOptional)
            assertEquals("second", second.name)
            assertTrue(calls.isEmpty())
            assertTrue(bare.annotations.isEmpty())
            val descriptorScan = grouped && !constructor
            val order = listOf("first", "second")
            assertEquals(if (descriptorScan) emptyList() else order, calls)
            assertEquals(Note("second"), second.annotations.single())
            assertEquals(Note("first"), first.annotations.single())
            assertSame(first.annotations, first.annotations)
            assertEquals(if (descriptorScan) listOf("declaration") + order else order, calls)
            assertEquals(Note("declaration"), fn.annotations.single())
            assertEquals(if (descriptorScan) listOf("declaration") + order else order + "declaration", calls)
        }
    }

    @Test fun anUnreadableSiblingFailsTheWholePhysicalReadAndCanBeRetried() {
        for (constructor in listOf(false, true)) {
            val calls = mutableListOf<String>()
            val failure = IllegalStateException("second")
            val fn = batched(false, constructor) {
                calls += it
                if (calls.size == 2) throw failure
            }
            val (first, second, bare) = fn.slots.takeLast(3)
            assertSame(failure, assertFails { first.annotations })
            assertEquals(listOf("first", "second"), calls)
            assertTrue(bare.annotations.isEmpty())
            assertEquals(Note("first"), first.annotations.single())
            assertEquals(Note("second"), second.annotations.single())
            assertEquals(listOf("first", "second", "second"), calls)
        }
    }

    private class Target {
        fun markedInput(input: Int = 7) = input
    }

    private fun method(
        grouped: Boolean, method: () -> List<Annotation>, argument: () -> List<Annotation>,
    ): BoundFunction {
        val builder = MetadataBuilder()
        builder.add(Target::markedInput, typeOf<(Target, Int) -> Int>(), FUNCTION_PUBLIC,
            builder.deferredAnnotations(grouped, false, method)) {
            val receiver = it[0] as Target
            if (isOmitted(it[1])) receiver.markedInput() else receiver.markedInput(it[1] as Int)
        }
        builder.plainParameter(null, PARAMETER_INSTANCE)
        builder.parameter("input", PARAMETER_VALUE or PARAMETER_OPTIONAL,
            builder.deferredAnnotations(grouped, false, argument))
        val fn = builder.build().functions.getValue(Target::markedInput)
        assertFailsWith<IllegalStateException> { builder.deferredAnnotations(grouped, false, method) }
        return BoundFunction(fn, Target())
    }

    @Test fun explicitArgumentsAndParameterKeysDoNotInitializeAnnotations() {
        val calls = mutableListOf<String>()
        val source = mutableListOf<Annotation>(Note("one"), Note("two"))
        val fn = method(false, { calls.add("method"); source }, { calls.add("parameter"); listOf(Note("input")) })
        val key = fn.parameters.single()
        val native = object : KParameter by key {
            override val annotations: List<Annotation> get() = error("native argument annotations")
        }
        val reference = object : CallableReference() {
            override fun computeReflected() = object : KCallable<Any?> by fn {
                override val parameters = listOf(native)
            }
        }
        assertSame(key, ParameterKeys.of(reference, fn.slots, fn.declaration.bits).single())
        assertEquals(11, fn.call(11))
        assertEquals(9, fn.callBy(mapOf(key to 9)))
        assertTrue(calls.isEmpty())
        assertEquals(7, fn.callBy(emptyMap()))
        assertEquals(listOf("method"), calls)
        source.clear()
        val notes = fn.annotations
        assertEquals<List<Annotation>>(listOf(Note("one"), Note("two")), notes)
        assertSame(notes, fn.annotations)
        assertFails { (notes as MutableList<*>).clear() }
        assertEquals<List<Annotation>>(listOf(Note("input")), key.annotations)
        assertSame(key.annotations, key.annotations)
        assertEquals(listOf("method", "parameter"), calls)
    }

    private class Constructed(val id: String = "fresh")

    @Test fun aConstructorWithOmissionsDoesNotReadItsOwnAnnotations() {
        for (grouped in listOf(false, true)) {
            val builder = MetadataBuilder()
            val broken = ExceptionInInitializerError("constructor annotation")
            var reads = 0
            val notes = builder.deferredAnnotations(grouped, true) { reads++; throw broken }
            builder.add(::Constructed, typeOf<(String) -> Constructed>(), FUNCTION_CONSTRUCTOR, notes) {
                if (isOmitted(it[0])) Constructed() else Constructed(it[0] as String)
            }
            builder.plainParameter("id", PARAMETER_VALUE or PARAMETER_OPTIONAL)
            val fn = builder.build().functions.getValue(::Constructed)
            assertEquals("fresh", (fn.callBy(emptyMap()) as Constructed).id)
            assertEquals("explicit", (fn.call("explicit") as Constructed).id)
            assertEquals(0, reads)
            assertSame(broken, assertFails { fn.annotations })
            assertEquals("fresh", (fn.callBy(emptyMap()) as Constructed).id)
            assertEquals(1, reads)
        }
    }

    @Test fun readingAnUnfinishedGroupDoesNotExcludeLaterMembers() {
        val builder = MetadataBuilder()
        val calls = mutableListOf<String>()
        fun row(label: String) = builder.deferredAnnotations(true, false) {
            calls.add(label)
            listOf(Note(label))
        }
        val first = row("first")
        assertEquals(Note("first"), first.single())
        val second = row("second")
        row("third")
        builder.build()
        assertEquals(listOf("first"), calls)
        assertEquals(Note("second"), second.single())
        assertEquals(Note("first"), first.single())
        assertEquals(listOf("first", "second", "third"), calls)
    }

    @Test fun descriptorReadsScanMembersBeforeConstructorsButConstructorReadsAreIndependent() {
        for (constructorFirst in listOf(false, true)) {
            val builder = MetadataBuilder()
            val calls = mutableListOf<String>()
            fun row(name: String, constructor: Boolean = false) =
                builder.deferredAnnotations(true, constructor) { calls.add(name); listOf(Note(name)) }
            val ctor = row("constructor", true)
            val first = row("method")
            val second = row("parameter")
            builder.build()
            if (constructorFirst) {
                assertEquals(Note("constructor"), ctor.single())
                assertEquals(listOf("constructor"), calls)
            }
            assertEquals(1, second.size)
            assertEquals(Note("method"), first[0])
            assertEquals(Note("parameter"), second[0])
            val expected = if (constructorFirst) listOf("constructor", "method", "parameter")
                else listOf("method", "parameter", "constructor")
            assertEquals(expected, calls)
        }
    }

    @Test fun aFailedAnnotationDoesNotPoisonOtherCallsOrExplicitArguments() {
        for (grouped in listOf(false, true)) {
            var attempts = 0
            val failure = ExceptionInInitializerError("broken enum")
            val fn = method(grouped, {
                if (++attempts == 1) throw failure
                throw NoClassDefFoundError("enum")
            }, { listOf(Note("input")) })
            assertSame(failure, assertFails { fn.callBy(emptyMap()) })
            assertEquals(22, fn.call(22))
            val key = fn.parameters.single()
            assertEquals(4, fn.callBy(mapOf(key to 4)))
            if (grouped) {
                assertSame(failure, assertFails { fn.annotations })
                assertSame(failure, assertFails { key.annotations })
                assertEquals(1, attempts)
            } else {
                assertFailsWith<NoClassDefFoundError> { fn.annotations }
                assertEquals<List<Annotation>>(listOf(Note("input")), key.annotations)
                assertEquals(2, attempts)
            }
        }
    }

    @Test fun aConcurrentInitializerCanPublishTheSameImmutableListWithoutWaitingOnItself() {
        for (grouped in listOf(false, true)) {
            val first = AtomicBoolean(true)
            val entered = CountDownLatch(1)
            val resume = CountDownLatch(1)
            val fn = method(grouped, {
                if (first.getAndSet(false)) {
                    entered.countDown()
                    check(resume.await(10, SECONDS))
                }
                listOf(Note("published"))
            }, { emptyList() })
            val owner = FutureTask { fn.annotations }
            val initializer = FutureTask { fn.annotations }
            thread(isDaemon = true) { owner.run() }
            val observed = try {
                assertTrue(entered.await(5, SECONDS))
                thread(isDaemon = true) { initializer.run() }
                initializer.get(5, SECONDS)
            } finally {
                resume.countDown()
            }
            assertSame(observed, owner.get(5, SECONDS))
            assertSame(observed, fn.annotations)
        }
    }
}
