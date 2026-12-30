package io.heapy.reflekt

import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.model.*
import kotlin.reflect.*
import kotlin.test.*

class MissingSignaturesTest {
    @Test fun anArrayDescriptorAndItsMissingComponentKeepDistinctDiagnostics() {
        val builder = MetadataBuilder()
        val failure = NoClassDefFoundError("[Lforeign/Element;").apply {
            initCause(ClassNotFoundException("foreign.Element"))
        }
        builder.row(builder.missingType(failure, false))
        builder.available()
        val rows = builder.build().functions
        val direct = assertFailsWith<ClassNotFoundException> { rows.getValue(Target::unavailable).call(Target()) }
        assertEquals("foreign.Element", direct.message)
        val sibling = assertFailsWith<NoClassDefFoundError> { rows.getValue(Target::plus).call(Target(), 1) }
        assertEquals("[Lforeign/Element;", sibling.message)
        assertEquals(direct.message, assertIs<ClassNotFoundException>(sibling.cause).message)
    }

    @Test fun aMissingArgumentDescribesTheMethodWithoutReadingTheDispatchClass() {
        for (jvm in listOf(false, true)) {
            val classes = HeaderClasses()
            val builder = MetadataBuilder(jvm)
            with(builder) {
                val receiver = classType(classes.child, false, false)
                val result = classType(classes.loadClass(HeaderCases.Right::class.java.name).kotlin, false, false)
                addPlain(Target::plus, FUNCTION_PUBLIC, result, receiver, typeOf<Int>()) { error("invoked") }
                plainParameter(null, PARAMETER_INSTANCE)
                plainParameter("delta", PARAMETER_VALUE)
                row(missingType(failure(), false))
            }
            val method = builder.build().functions.getValue(Target::plus)
            val error = assertFailsWith<IllegalArgumentException> { method.callBy(emptyMap()) }
            assertContains(error.message.orEmpty(), "Missing argument INSTANCE")
            assertEquals(listOf("right"), classes.reads)
            assertFailsWith<NoClassDefFoundError> { method.call(Target(), 1) }
            assertEquals(listOf("right"), classes.reads)
        }
    }

    @Test fun aMissingGenericArgumentOnOneMethodDoesNotIntroduceCallerChecksOnItsSibling() {
        val classes = HeaderClasses()
        val builder = MetadataBuilder(true)
        with(builder) {
            val absent = missingType(failure(), false)
            row(classType(List::class, false, false, KTypeProjection.invariant(absent)))
            addPlain(Target::optional, FUNCTION_PUBLIC, classType(classes.child, true, false), typeOf<Target>(), null) {
                (it[0] as Target).optional()
            }
            plainParameter(null, PARAMETER_INSTANCE)
        }
        val rows = builder.build().functions
        assertFailsWith<TypeNotPresentException> { rows.getValue(Target::unavailable).call(Target()) }
        assertNull(rows.getValue(Target::optional).call(Target()))
        assertTrue(classes.reads.isEmpty())
    }

    private class Target {
        var state = 0
        fun plus(delta: Int = 7) = delta + 1000
        fun unavailable() = "value"
        fun other() = "other"
        fun optional(): HeaderCases.Child? = null
        fun <T> read(): T? = null
    }

    private class Overloaded(val value: String) {
        constructor() : this("default")
        fun read() = value
    }

    private fun failure(name: String = "foreign.Missing") =
        NoClassDefFoundError(name.replace('.', '/')).apply { initCause(ClassNotFoundException(name)) }

    private fun MetadataBuilder.available() {
        addPlain(Target::plus, FUNCTION_PUBLIC, typeOf<Int>(), typeOf<Target>(), typeOf<Int>()) { args ->
            (args.first() as Target).plus(args[1] as Int)
        }
        plainParameter(null, PARAMETER_INSTANCE)
        plainParameter("delta", PARAMETER_VALUE or PARAMETER_OPTIONAL)
    }

    private fun MetadataBuilder.row(token: KType, reference: KFunction<*> = Target::unavailable) {
        addPlain(reference, FUNCTION_PUBLIC, token, typeOf<Target>(), null) { error("invoked absent signature") }
        plainParameter(null, PARAMETER_INSTANCE)
    }

    private fun MetadataBuilder.constructor() =
        addPlain(::Target, FUNCTION_PUBLIC or FUNCTION_CONSTRUCTOR, typeOf<Target>(), null, null) { Target() }

    @Test fun lookupPreservesKeysAndCallerErrorsAcrossBothReadOrders() {
        for (jvm in listOf(false, true)) for (first in listOf(false, true)) {
            val builder = MetadataBuilder(jvm)
            with(builder) {
                if (first) available()
                val unknown = missingType(failure(), nullable = true)
                row(unknown)
                row(missingType(failure("another.Class"), nullable = false), Target::other)
                if (!first) available()
                constructor()
            }
            val rows = builder.build().functions
            val obj = assertIs<Target>(rows.getValue(::Target).call())
            val method = rows.getValue(Target::plus)
            val (key, delta) = method.parameters
            assertEquals(KParameter.Kind.INSTANCE, key.kind)
            assertEquals(typeOf<Target>(), key.type)
            assertEquals(emptyList(), key.annotations)
            assertEquals("delta", delta.name)
            assertEquals(KParameter.Kind.VALUE, delta.kind)
            assertTrue(delta.isOptional)
            assertEquals(typeOf<Int>(), method.returnType)
            if (jvm) assertFailsWith<NoClassDefFoundError> { delta.annotations }
            else assertEquals(emptyList(), delta.annotations)
            val direct = assertFailsWith<NoClassDefFoundError> { method.call(obj, 3) }
            val named = assertFailsWith<NoClassDefFoundError> { method.callBy(mapOf(key to obj)) }
            assertNotSame(direct, named)
            for (error in listOf(direct, named)) {
                assertEquals("foreign/Missing", error.message)
                assertEquals("foreign.Missing", assertIs<ClassNotFoundException>(error.cause).message)
            }
            val unknown = rows.getValue(Target::unavailable)
            assertNull(unknown.returnType.classifier)
            assertTrue(unknown.returnType.isMarkedNullable)
            assertTrue(unknown.returnType.arguments.isEmpty())
            assertTrue(unknown.returnType.annotations.isEmpty())
            assertEquals("foreign.Missing", assertFailsWith<ClassNotFoundException> { unknown.call(obj) }.message)
            val other = rows.getValue(Target::other)
            assertFalse(other.returnType.isMarkedNullable)
            assertEquals("another.Class", assertFailsWith<ClassNotFoundException> { other.call(obj) }.message)
            assertFailsWith<IllegalStateException> { builder.missingType(failure(), false) }
        }
    }

    @Test fun genericArgumentsOnlyFailWhenResolvingTheirOwnCaller() {
        val builder = MetadataBuilder(true)
        with(builder) {
            val absent = missingType(failure(), false)
            val nested = classType(List::class, false, false, KTypeProjection.invariant(absent))
            val result = classType(Map::class, false, false, KTypeProjection.STAR, KTypeProjection.invariant(nested))
            row(result)
            available()
        }
        val rows = builder.build().functions
        val obj = Target()
        assertEquals(1003, rows.getValue(Target::plus).call(obj, 3))
        val row = rows.getValue(Target::unavailable)
        val direct = assertFailsWith<TypeNotPresentException> { row.call(obj) }
        val named = assertFailsWith<TypeNotPresentException> { row.callBy(mapOf(row.parameters.single() to obj)) }
        for (failure in listOf(direct, named)) {
            assertEquals("foreign.Missing", failure.typeName())
            assertEquals(failure.typeName(), assertIs<ClassNotFoundException>(failure.cause).message)
        }
    }

    @Test fun missingConstructorDescriptorsCannotPoisonTheMethodTable() {
        val empty: KFunction0<Overloaded> = ::Overloaded
        val input: KFunction1<String, Overloaded> = ::Overloaded
        for (jvm in listOf(false, true)) {
            val builder = MetadataBuilder(jvm)
            with(builder) {
                val owner = typeOf<Overloaded>()
                val flags = FUNCTION_PUBLIC or FUNCTION_CONSTRUCTOR
                addPlain(input, flags, owner, missingType(failure(), false), null) { error("input") }
                plainParameter("value", PARAMETER_VALUE)
                addPlain(empty, flags, owner, null, null) { error("empty") }
                addPlain(Overloaded::read, FUNCTION_PUBLIC, typeOf<String>(), owner, null) {
                    (it.single() as Overloaded).read()
                }
                plainParameter(null, PARAMETER_INSTANCE)
            }
            val rows = builder.build().functions
            assertEquals("value", rows.getValue(input).parameters.single().name)
            assertFailsWith<ClassNotFoundException> { rows.getValue(input).call("arg") }
            val sibling = rows.getValue(empty)
            assertFailsWith<NoClassDefFoundError> { sibling.call() }
            assertFailsWith<NoClassDefFoundError> { sibling.callBy(emptyMap()) }
            assertEquals("default", rows.getValue(Overloaded::read).call(Overloaded()))
        }
    }

    @Test fun aMissingMethodAlsoBlocksWritesButLeavesTheSyntheticSetterKeyReadable() {
        for (synthetic in listOf(false, true)) {
            val builder = MetadataBuilder(true)
            with(builder) {
                addPlain(Target::state, FUNCTION_PUBLIC, typeOf<Int>(), typeOf<Target>(), null) { (it[0] as Target).state }
                plainParameter(null, PARAMETER_INSTANCE)
                addPlain(Target::state, FUNCTION_PUBLIC or FUNCTION_SETTER, typeOf<Unit>(), typeOf<Target>(), typeOf<Int>()) {
                    (it[0] as Target).state = it[1] as Int
                }
                plainParameter(null, PARAMETER_INSTANCE)
                plainParameter(if (synthetic) null else "value", PARAMETER_VALUE)
                row(missingType(failure(), false))
            }
            val table = builder.build()
            val obj = Target()
            val setter = table.setters.getValue(Target::state)
            val (key, value) = setter.parameters
            assertTrue(key.annotations.isEmpty())
            if (synthetic) assertTrue(value.annotations.isEmpty())
            else assertFailsWith<NoClassDefFoundError> { value.annotations }
            assertFailsWith<NoClassDefFoundError> { table.functions.getValue(Target::state).call(obj) }
            assertFailsWith<NoClassDefFoundError> { setter.call(obj, 42) }
            assertFailsWith<NoClassDefFoundError> { setter.callBy(mapOf(key to obj, value to 42)) }
            assertEquals(0, obj.state)
        }
    }

    @Test fun methodBoundsAffectSiblingCallsOnlyWhenErasedIntoTheDescriptor() {
        val read: KFunction1<Target, String?> = Target::read
        for (nested in listOf(false, true)) {
            val builder = MetadataBuilder(true)
            with(builder) {
                declare(read, "T", KVariance.INVARIANT)
                val token = missingType(failure(), false)
                bounds(0, if (nested) classType(List::class, false, false, KTypeProjection.invariant(token)) else token)
                row(parameterType(0, true), read)
                available()
            }
            val rows = builder.build().functions
            val obj = Target()
            val method = rows.getValue(read)
            val other = rows.getValue(Target::plus)
            if (nested) {
                assertFailsWith<TypeNotPresentException> { method.call(obj) }
                assertEquals(1003, other.call(obj, 3))
            } else {
                assertFailsWith<ClassNotFoundException> { method.call(obj) }
                assertFailsWith<NoClassDefFoundError> { other.call(obj, 3) }
            }
        }
    }

    @Test fun initializationFailuresAreNeverTreatedAsOptionalClasses() {
        val builder = MetadataBuilder()
        val failure = NoClassDefFoundError("Could not initialize class Owner")
        for (error in listOf(failure, NoClassDefFoundError().apply { initCause(ExceptionInInitializerError()) })) {
            assertSame(error, assertFailsWith<NoClassDefFoundError> { builder.missingType(error, false) })
        }
        val unnamed = NoClassDefFoundError("pkg/Nested\$Member").apply { initCause(ClassNotFoundException()) }
        builder.row(builder.missingType(unnamed, false))
        val failed = builder.build().functions.getValue(Target::unavailable)
        assertEquals("pkg.Nested\$Member", assertFailsWith<ClassNotFoundException> { failed.call(Target()) }.message)
    }
}
