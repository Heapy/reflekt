package io.heapy.reflekt

import io.heapy.reflekt.access.expose
import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.setIndexedAccessible
import io.heapy.reflekt.types.resolveSubtype
import java.lang.reflect.InvocationTargetException
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.reflect.KType
import kotlin.reflect.KTypeProjection
import kotlin.reflect.KVariance
import kotlin.reflect.typeOf
import kotlin.test.*

class ArgumentMatrixTest {
    class Conversion(val amount: Int, val label: String?) {
        fun apply(enabled: Boolean, delta: Int) = if (enabled) amount + delta else amount
    }

    @Test fun onlyMethodHandleReflectionReportsConversionCauses() {
        fun checkMode(version: String?, implementation: String?, detailed: Boolean) {
            val errors = ConversionErrors(version, implementation)
            for (constructor in listOf(false, true)) {
                for (invalid in listOf(null, "wrong")) {
                    val rejection = IllegalArgumentException()
                    assertSame(rejection, errors.argument(rejection, invalid, constructor))
                    when {
                        !detailed -> assertNull(rejection.cause)
                        invalid == null -> assertIs<NullPointerException>(rejection.cause)
                        constructor -> assertIs<ClassCastException>(rejection.cause)
                        else -> assertNull(rejection.cause)
                    }
                }
            }
            val cause = NullPointerException()
            val rejected = IllegalArgumentException(cause)
            assertSame(cause, errors.argument(rejected, null, constructor = true).cause)
            assertSame(cause, errors.construction(rejected).cause)
            val initialization = ExceptionInInitializerError()
            assertSame(initialization, errors.construction(initialization))
            assertNull(initialization.cause)
        }
        checkMode(null, null, false)
        checkMode("0.9", null, false)
        checkMode("17", "true", false)
        checkMode("18", null, true)
        checkMode("21", "false", false)
        checkMode("21", "fields", false)
        checkMode("21", "methods", true)
        checkMode("22", "false", true)
        checkMode("25", null, true)
    }

    @Test fun rejectedSlotsHaveTheSameCauseAsThisJvmWithoutEnteringTheTarget() {
        val type = Conversion::class.java
        val constructor = type.getConstructor(Int::class.java, String::class.java)
        val method = type.getMethod("apply", Boolean::class.java, Int::class.java)
        val owner = Conversion(1, null)
        val declarations = buildMetadata {
            add(::Conversion, typeOf<(Int, String?) -> Conversion>(), FUNCTION_CONSTRUCTOR, emptyList()) {
                Conversion(intArgument(it[0]), it[1] as String?)
            }
            plainParameter("amount", PARAMETER_VALUE)
            plainParameter("label", PARAMETER_VALUE)
            add(Conversion::apply, typeOf<(Conversion, Boolean, Int) -> Int>(), FUNCTION_CHECKED_BODY, emptyList()) {
                if (it[1] !is Boolean) rejectPrimitive(it[1])
                (it[0] as Conversion).apply(it[1] as Boolean, intArgument(it[2]))
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("enabled", PARAMETER_VALUE)
            plainParameter("delta", PARAMETER_VALUE)
        }.functions
        val create = declarations.getValue(::Conversion)
        val update = declarations.getValue(Conversion::apply)
        fun cause(call: () -> Any?) = assertFailsWith<IllegalArgumentException> { call() }.cause?.javaClass
        for (invalid in listOf(null, "wrong", 1.5)) {
            val expected = cause { constructor.newInstance(invalid, "ok") }
            assertEquals(expected, cause { create.call(invalid, "ok") })
            assertEquals(expected, cause { create.callBy(create.parameters.zip(listOf(invalid, "ok")).toMap()) })
            assertEquals(cause { method.invoke(owner, invalid, 3) }, cause { update.call(owner, invalid, 3) })
            assertEquals(cause { method.invoke(owner, true, invalid) }, cause { update.call(owner, true, invalid) })
        }
        assertEquals(cause { constructor.newInstance(3, 5) }, cause { create.call(3, 5) })
        val primitive = assertFailsWith<IllegalArgumentException> { rejectPrimitive(null) }
        assertSame(primitive, constructionFailure(primitive))
        assertEquals(cause { constructor.newInstance(null, null) }, primitive.cause?.javaClass)
        val wrongType = assertFailsWith<IllegalArgumentException> { rejectPrimitive("bad") }
        assertNull(wrongType.cause)
        assertEquals(cause { constructor.newInstance(3, 5) }, constructionFailure(wrongType).cause?.javaClass)
        val initialization = ExceptionInInitializerError()
        assertSame(initialization, constructionFailure(initialization))
        assertNull(cause { create.call(null) })
        assertEquals(4, update.call(owner, true, 3.toByte()))
    }

    @JvmInline private value class Code(val value: Int)
    private class Reader {
        fun read(key: Code = Code(7), boxed: Code?) = key.value + (boxed?.value ?: 0)
    }

    @Test fun onlyUnboxedValuesAreCheckedBeforeAccessAndReceiverValidation() {
        var calls = 0
        val table = buildMetadata {
            add(Reader::read, typeOf<(Reader, Code, Code?) -> Int>(), FUNCTION_PRIVATE, emptyList()) { args ->
                calls++
                val receiver = args[0] as Reader
                val boxed = args[2] as Code?
                if (isOmitted(args[1])) receiver.read(boxed = boxed)
                else receiver.read(args[1] as Code? ?: Code(0), boxed)
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("key", PARAMETER_VALUE or PARAMETER_UNBOXES_VALUE or PARAMETER_OPTIONAL)
            plainParameter("boxed", PARAMETER_VALUE)
        }
        val method = table.expose(Reader::read)
        val raw = table.functions.getValue(Reader::read)
        val reader = Reader()
        val bound = BoundFunction(raw, reader)
        fun rejected(call: () -> Any?) {
            assertNull(assertFailsWith<IllegalArgumentException> { call() }.cause)
            assertEquals(0, calls)
        }
        rejected { raw.call(reader, 7, null) }
        rejected { method.call(null, "wrong", null) }
        rejected { method.call(reader, 7, null) }
        rejected { method.callBy(method.parameters.zip(listOf(reader, 7, null)).toMap()) }
        rejected { bound.call(7, null) }
        rejected { bound.callBy(bound.parameters.zip(listOf(7, null)).toMap()) }
        assertFailsWith<NullPointerException> { method.call(null, Code(1), "wrong") }
        assertFailsWith<IllegalAccessException> { method.call(reader, null, 2) }
        assertFailsWith<IllegalAccessException> { method.call(reader, Code(1), 2) }
        assertEquals(0, calls)
        setIndexedAccessible(method, true)
        assertEquals(3, method.call(reader, null, Code(3)))
        assertEquals(4, bound.call(Code(4), null))
        assertEquals(9, bound.callBy(mapOf(bound.parameters.last() to Code(2))))
        assertEquals(3, calls)
    }

    @Test fun primitiveConversionsFollowJvmWideningOnly() {
        val byte = (-7).toByte()
        val short = (-257).toShort()
        val char = '\uffff'
        assertEquals((-7).toShort(), shortArgument(byte))
        assertEquals(short, shortArgument(short))
        assertEquals(-257, intArgument(short))
        assertEquals(65535, intArgument(char))
        assertEquals(-7L, longArgument(byte))
        assertEquals(65535L, longArgument(char))
        assertEquals(Long.MAX_VALUE, longArgument(Long.MAX_VALUE))
        assertEquals(Long.MIN_VALUE.toFloat(), floatArgument(Long.MIN_VALUE))
        assertEquals(Float.NEGATIVE_INFINITY, floatArgument(Float.NEGATIVE_INFINITY))
        assertEquals(16777217.0, doubleArgument(16777217))
        assertEquals(Long.MAX_VALUE.toDouble(), doubleArgument(Long.MAX_VALUE))
        assertEquals(Float.MIN_VALUE.toDouble(), doubleArgument(Float.MIN_VALUE))
        assertEquals(-0.0, doubleArgument(-0.0))
        assertFailsWith<IllegalArgumentException> { shortArgument(char) }
        assertFailsWith<IllegalArgumentException> { intArgument(1L) }
        assertFailsWith<IllegalArgumentException> { longArgument(1f) }
        assertFailsWith<IllegalArgumentException> { floatArgument(1.0) }
        assertFailsWith<IllegalArgumentException> { doubleArgument(null) }
    }

    private class Target {
        var defaults = 0
        fun split(first: Int = ++defaults, middle: Int, last: Int = ++defaults) = listOf(first, middle, last)
        fun numbers(first: Int = ++defaults, a: Short, b: Int, c: Long, d: Float, e: Double, boxed: Int?) =
            listOf(first, a, b, c, d, e, boxed)
        fun render(text: String, tag: String? = "unset") = text + tag
        fun join(vararg items: String) = items.joinToString()
        suspend fun echo(text: String) = text
    }

    private class EmptyConstructor {
        init { throw IllegalArgumentException("empty body") }
    }

    @Test fun noReceiverIsReadWhenAnEmptyConstructorThrows() {
        val create = buildMetadata {
            add(::EmptyConstructor, typeOf<() -> EmptyConstructor>(), FUNCTION_CONSTRUCTOR, emptyList()) { EmptyConstructor() }
        }.functions.getValue(::EmptyConstructor)
        val failure = assertFailsWith<InvocationTargetException> { create.call() }
        assertEquals("empty body", assertIs<IllegalArgumentException>(failure.cause).message)
    }

    @Test fun aBadReceiverDoesNotResolveAnUnavailableParameterType() {
        val signature = typeOf<(Target, String, String?) -> String>()
        val missing = object : KType by typeOf<String>() {
            override val classifier get() = throw TypeNotPresentException("missing.Text", null)
        }
        val delayed = object : KType by signature {
            override val arguments = signature.arguments.toMutableList().apply {
                this[1] = KTypeProjection.invariant(missing)
            }
        }
        val function = buildMetadata {
            add(Target::render, delayed, FUNCTION_PUBLIC, emptyList()) {
                (it[0] as Target).render(it[1] as String, it[2] as String?)
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("text", PARAMETER_VALUE)
            plainParameter("tag", PARAMETER_VALUE)
        }.functions.getValue(Target::render)
        assertFailsWith<IllegalArgumentException> { function.call("foreign", 1, null) }
        assertFailsWith<NullPointerException> { function.call(null, 1, null) }
        assertFailsWith<TypeNotPresentException> { function.call(Target(), 1, null) }
    }

    @Test fun anInvalidArgumentBetweenTwoDefaultsNeverEntersTheBoundOrUnboundInvoker() {
        var calls = 0
        val fn = buildMetadata {
            add(Target::split, typeOf<(Target, Int, Int, Int) -> List<Int>>(), FUNCTION_PUBLIC, emptyList()) { args ->
                calls++
                check(isOmitted(args[1]) && isOmitted(args[3]))
                (args[0] as Target).split(middle = intArgument(args[2]))
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("first", PARAMETER_VALUE or PARAMETER_OPTIONAL)
            plainParameter("middle", PARAMETER_VALUE)
            plainParameter("last", PARAMETER_VALUE or PARAMETER_OPTIONAL)
        }.functions.getValue(Target::split)
        for (bound in listOf(false, true)) {
            val target = Target()
            val view = if (bound) BoundFunction(fn, target) else fn
            val middle = view.parameters.single { it.name == "middle" }
            val receiver = if (bound) emptyMap() else mapOf(view.parameters.first() to target)
            val before = calls
            assertFailsWith<IllegalArgumentException> { view.callBy(receiver + (middle to 8L)) }
            assertEquals(before, calls)
            assertEquals(0, target.defaults)
            assertEquals(listOf(1, 8, 2), view.callBy(receiver + (middle to 8.toShort())))
            assertEquals(before + 1, calls)
            assertEquals(2, target.defaults)
        }
    }

    @Test fun invalidLaterSlotsFailBeforeTheFirstDefaultOrInvocation() {
        val target = Target()
        var calls = 0
        val function = buildMetadata {
            val signature = typeOf<(Target, Int, Short, Int, Long, Float, Double, Int?) -> List<Number?>>()
            add(Target::numbers, signature, FUNCTION_PUBLIC, emptyList()) { args ->
                calls++
                check(isOmitted(args[1]))
                (args[0] as Target).numbers(a = shortArgument(args[2]), b = intArgument(args[3]),
                    c = longArgument(args[4]), d = floatArgument(args[5]), e = doubleArgument(args[6]),
                    boxed = args[7] as Int?)
            }
            parameter(null, PARAMETER_INSTANCE, emptyList())
            parameter("first", PARAMETER_VALUE or PARAMETER_OPTIONAL, emptyList())
            for (name in listOf("a", "b", "c", "d", "e", "boxed")) parameter(name, PARAMETER_VALUE, emptyList())
        }.functions.getValue(Target::numbers)
        val p = function.parameters
        val valid = mapOf(p[0] to target, p[2] to 2.toByte(), p[3] to 'A', p[4] to 4, p[5] to 5L, p[6] to 6f, p[7] to null)
        for ((slot, bad) in listOf(2 to 2, 3 to 3L, 4 to 4f, 5 to 5.0, 6 to "6", 7 to 7.toByte(), 2 to null)) {
            assertFailsWith<IllegalArgumentException>("slot $slot") { function.callBy(valid + (p[slot] to bad)) }
            assertEquals(0, calls)
            assertEquals(0, target.defaults)
        }
        assertEquals(listOf<Number?>(1, 2.toShort(), 65, 4L, 5f, 6.0, null), function.callBy(valid))
        assertEquals(1, calls)
        assertEquals(1, target.defaults)
        // Lite declines inherited defaults. A default on this declaration must still run once.
        assertEquals(listOf<Number?>(2, 2.toShort(), 65, 4L, 5f, 6.0, null),
            function.dispatchBy(valid, p, null, useOverrideDefaults = false))
        assertEquals(2, calls)
        assertEquals(2, target.defaults)
    }

    private open class Parent {
        val failure = IllegalArgumentException("entered target")
        open fun read(value: Int = 1): Int = throw failure
    }
    private class Child : Parent() {
        override fun read(value: Int) = super.read(value)
    }

    @Test fun localDefaultStubUsesItsWiderReceiverWhenClassifyingTargetFailures() {
        var observed: Arguments? = null
        val fn = buildMetadata {
            add(Child::read, typeOf<(Child, Int) -> Int>(), FUNCTION_PUBLIC, emptyList()) { args ->
                observed = args
                if (isOmitted(args[1])) (args[0] as Parent).read()
                else (args[0] as Child).read(args[1] as Int)
            }
            erasedParameter(null, PARAMETER_INSTANCE, emptyList(), null, Parent::class)
            parameter("value", PARAMETER_VALUE or PARAMETER_OPTIONAL or PARAMETER_OVERRIDE_DEFAULT, emptyList())
        }.functions.getValue(Child::read)
        val parent = Parent()
        val child = Child()
        val receiver = fn.parameters.first()
        val direct = arrayOf<Any?>(child, 1)
        assertSame(child.failure, assertFailsWith<InvocationTargetException> { fn.dispatch(direct, null) }.cause)
        assertTrue(direct === observed)
        assertFailsWith<IllegalArgumentException> { fn.call(parent, 1) }
        fun omitted(owner: Any?) = fn.callBy(mapOf(receiver to owner))
        assertSame(parent.failure, assertFailsWith<InvocationTargetException> { omitted(parent) }.cause)
        assertIs<NullPointerException>(assertFailsWith<InvocationTargetException> { omitted(null) }.cause)
        assertFailsWith<IllegalArgumentException> { omitted("foreign") }
    }

    @Test fun rawAndManagedSuspendCallsUseExactlyOneContinuationSlot() {
        val target = Target()
        var calls = 0
        val function = buildMetadata {
            add(Target::echo, typeOf<(Target, String) -> String>(), FUNCTION_SUSPEND, emptyList()) { args ->
                calls++
                check(args.size == 3 && args[0] === target && args[1] == "value")
                args[2]
            }
            parameter(null, PARAMETER_INSTANCE, emptyList())
            parameter("text", PARAMETER_VALUE, emptyList())
        }.functions.getValue(Target::echo)
        val bound = BoundFunction(function, target)
        val completion = Continuation<Any?>(EmptyCoroutineContext) { error("Unexpected resume") }
        assertFailsWith<IllegalArgumentException> { function.call(target, "value") }
        assertFailsWith<IllegalArgumentException> { bound.call("value", "wrong") }
        assertFailsWith<IllegalArgumentException> { bound.dispatch(arrayOf("value", completion), completion) }
        assertEquals(0, calls)
        assertNull(function.call(target, "value", null))
        assertSame(completion, bound.call("value", completion))
        assertSame(completion, function.dispatch(arrayOf(target, "value"), completion))
        assertSame(completion, bound.dispatchBy(mapOf("text" to "value"), listOf("text"), completion, true))
        assertEquals(4, calls)
    }

    private object Settings {
        fun read(value: Int = 3) = value
    }

    private class Numeric<T> where T : Comparable<T>, T : Number {
        fun measure(value: T) = value
    }

    @Test fun erasureSelectsTheClassBoundButSubtypeQueriesKeepEveryBound() {
        val method = Numeric<Int>::measure
        val parameter = buildMetadata {
            declare(Numeric::class, "T", KVariance.INVARIANT)
            val type = parameterType(0, false)
            val comparable = classType(Comparable::class, false, false, KTypeProjection.invariant(type))
            bounds(0, comparable, typeOf<Number>())
            addPlain(method, FUNCTION_PUBLIC, type, typeOf<Numeric<*>>(), type) { it[1] }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("value", PARAMETER_VALUE)
        }.functions.getValue(method).parameters.last()
        assertEquals(Number::class.java, parameter.erasedClass())
        assertEquals(true, resolveSubtype(parameter.type, typeOf<Comparable<*>>()))
        assertEquals(true, resolveSubtype(parameter.type, typeOf<Number>()))
        assertEquals(false, resolveSubtype(parameter.type, typeOf<String>()))
    }

    @Test fun objectReceiversAreCheckedBeforeAccessIncludingNamedOmissions() {
        val method = buildMetadata {
            add(Settings::read, typeOf<(Settings, Int) -> Int>(), FUNCTION_PRIVATE, emptyList()) {
                if (isOmitted(it[1])) Settings.read() else Settings.read(it[1] as Int)
            }
            parameter(null, PARAMETER_INSTANCE or PARAMETER_OBJECT_RECEIVER, emptyList())
            parameter("value", PARAMETER_VALUE or PARAMETER_OPTIONAL, emptyList())
        }.expose(Settings::read)
        val key = method.parameters.first()
        for (invalid in listOf(null, "wrong")) {
            assertFailsWith<IllegalArgumentException> { method.call(invalid, 1) }
            assertFailsWith<IllegalArgumentException> { method.callBy(mapOf(key to invalid)) }
        }
        assertFailsWith<IllegalAccessException> { method.callBy(mapOf(key to Settings)) }
        setIndexedAccessible(method, true)
        assertEquals(3, method.callBy(mapOf(key to Settings)))
    }

    @Test fun typeAndNullFailuresDuringUnpackingAreClassifiedBeforeTheyReachTheTarget() {
        val target = Target()
        val table = buildMetadata {
            add(Target::render, typeOf<(Target, String, String?) -> String>(), FUNCTION_PUBLIC, emptyList()) { args ->
                val owner = args[0]!! as Target
                val text = args[1]!! as String
                if (isOmitted(args[2])) owner.render(text) else owner.render(text, args[2] as String?)
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("text", PARAMETER_VALUE)
            plainParameter("tag", PARAMETER_VALUE or PARAMETER_OPTIONAL)
            add(Target::join, typeOf<(Target, Array<String>) -> String>(), FUNCTION_PUBLIC, emptyList()) {
                (it[0]!! as Target).join()
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("items", PARAMETER_VALUE or PARAMETER_VARARG)
        }
        val render = table.functions.getValue(Target::render)
        val join = table.functions.getValue(Target::join)
        val (owner, text) = render.parameters
        assertEquals("okunset", render.callBy(mapOf(owner to target, text to "ok")))
        assertFailsWith<IllegalArgumentException> { render.callBy(mapOf(owner to target, text to 7)) }
        assertFailsWith<IllegalArgumentException> { render.call(target, "x", 1) }
        assertFailsWith<NullPointerException> { render.call(null, "x", "y") }
        val thrown = assertFailsWith<InvocationTargetException> { render.callBy(mapOf(owner to null, text to "x")) }
        assertIs<NullPointerException>(thrown.cause)
        assertEquals("", join.callBy(mapOf(join.parameters.first() to target)))
        assertFailsWith<NullPointerException> { join.callBy(mapOf(join.parameters.first() to null)) }
    }
}
