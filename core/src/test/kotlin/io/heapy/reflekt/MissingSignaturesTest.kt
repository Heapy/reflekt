package io.heapy.reflekt

import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.model.*
import kotlin.reflect.*
import kotlin.test.*

class MissingSignaturesTest {
    private class Target {
        fun plus(delta: Int = 7) = delta + 1000
        fun unavailable() = "value"
        fun other() = "other"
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
