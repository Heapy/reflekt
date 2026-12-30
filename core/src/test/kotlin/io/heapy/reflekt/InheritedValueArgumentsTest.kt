package io.heapy.reflekt

import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.*
import io.heapy.reflekt.model.*
import kotlin.reflect.*
import kotlin.test.*

class InheritedValueArgumentsTest {
    @JvmInline private value class Code(val value: Int)
    @JvmInline private value class Label(val value: String)
    private open class Parent<T>
    private class Numbers : Parent<Code>()
    private class Text : Parent<Label>()
    private class Plain : Parent<String>()
    private class Forward<T> : Parent<T>()

    private fun parent(nullable: Boolean, invoke: PairInvoker) = buildMetadata {
        declare(Parent::class, "T", KVariance.INVARIANT)
        val type = parameterType(0, nullable)
        val method = SharedFunction(2, Parent::class.java, "echo", "echo(Ljava/lang/Object;)Ljava/lang/Object;")
        addPlain(method, FUNCTION_DECLARED or FUNCTION_PAIR_BODY, type, typeOf<Parent<*>>(), type, invoke)
        plainParameter(null, PARAMETER_INSTANCE)
        plainParameter("value", PARAMETER_VALUE or PARAMETER_OPTIONAL)
        complete(COMPLETE_FUNCTIONS)
    }

    private fun link(owner: KClass<*>, edge: KType, parent: ClassMetadata, zero: () -> Any): GeneratedFunction {
        val child = MetadataBuilder().apply {
            supertypes(listOf(edge))
            valueArgument(Code::class, false, zero)
            valueArgument(Label::class, true, zero)
            complete(COMPLETE_DECLARED_FUNCTIONS)
        }
        val parents = mapOf(Parent::class to parent)
        return child.buildFor(owner, linkingClass(CLASS_LINK_MEMBERS), parents::get).functions.values.single()
    }

    @Test fun projectedSlotsUseTheInstalledBodyAndOnlyBoxExplicitNulls() {
        var boxes = 0
        var calls = 0
        val parent = parent(false) { _, value ->
            calls++
            if (isOmitted(value)) Code(9) else value
        }
        val echo = link(Numbers::class, typeOf<Parent<Code>>(), parent) { boxes++; Code(0) }
        val receiver = Numbers()
        val bound = BoundFunction(echo, receiver)
        val key = bound.parameters.single()
        assertFailsWith<IllegalArgumentException> { echo.call(receiver, 1) }
        assertFailsWith<IllegalArgumentException> { bound.callBy(mapOf(key to Label("x"))) }
        assertEquals(0, calls)
        val explicit: Any = Code(5)
        assertSame(explicit, echo.call(receiver, explicit))
        assertEquals(Code(9), bound.callBy(emptyMap()))
        assertEquals(0, boxes)
        assertEquals(Code(0), bound.call(null))
        assertEquals(Code(0), bound.callBy(mapOf(key to null)))
        assertEquals(2, boxes)
        assertEquals(4, calls)
        // The class that declared T still accepts any reference, including null.
        val original = parent.functions.values.single()
        assertNull(original.call(receiver, null))
        assertEquals(3, original.call(receiver, 3))
    }

    @Test fun onlyNullableValuesWithAnUnboxedRepresentationCheckTheirWrappers() {
        val parent = parent(true) { _, value -> value }
        val numbers = link(Numbers::class, typeOf<Parent<Code>>(), parent) { error("boxed") }
        val text = link(Text::class, typeOf<Parent<Label>>(), parent) { error("nullable") }
        assertNull(numbers.call(Numbers(), null))
        assertEquals(3, numbers.call(Numbers(), 3))
        assertNull(text.call(Text(), null))
        assertEquals(Label("ok"), text.call(Text(), Label("ok")))
        assertFailsWith<IllegalArgumentException> { text.call(Text(), "raw") }
    }

    @Test fun bindingOneGenericEdgeDoesNotAdaptExistingConcreteValueSlots() {
        val original = PairInvoker { _, argument -> argument }
        val table = buildMetadata {
            declare(Parent::class, "T", KVariance.INVARIANT)
            val method = SharedFunction(2, Parent::class.java, "fixed", "fixed(I)I")
            addPlain(method, FUNCTION_DECLARED or FUNCTION_PAIR_BODY, typeOf<Code>(), typeOf<Parent<*>>(),
                typeOf<Code>(), original)
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("value", PARAMETER_VALUE or PARAMETER_UNBOXES_VALUE)
            complete(COMPLETE_FUNCTIONS)
        }
        val fn = link(Numbers::class, typeOf<Parent<Code>>(), table) { error("already a value slot") }
        assertSame(original, fn.body)
        assertEquals(Code(4), fn.call(Numbers(), Code(4)))
        assertFailsWith<IllegalArgumentException> { fn.call(Numbers(), 4) }
    }

    @Test fun unrelatedBindingsLeaveOrdinaryAndStillGenericSlotsErased() {
        val invoke = PairInvoker { _, value -> value }
        val parent = parent(false, invoke)
        val plain = link(Plain::class, typeOf<Parent<String>>(), parent) { error("unrelated") }
        assertSame(invoke, plain.body)
        assertEquals(2, plain.call(Plain(), 2))
        val builder = MetadataBuilder().apply {
            declare(Forward::class, "T", KVariance.INVARIANT)
            bounds(0, typeOf<Any?>())
            supertypes(listOf(classType(Parent::class, false, false,
                KTypeProjection.invariant(parameterType(0, false)))))
            valueArgument(Code::class, false) { error("still generic") }
            complete(COMPLETE_DECLARED_FUNCTIONS)
        }
        val model = builder.buildFor(Forward::class, linkingClass(CLASS_LINK_MEMBERS)) { parent }
        val forwarded = model.functions.values.single()
        assertSame(invoke, forwarded.body)
        assertEquals(model.typeParameters!!.single(), forwarded.parameters.last().type.classifier)
        assertNull(forwarded.call(Forward<Code>(), null))
    }

    @Test fun theFirstBoxSnapshotsEverySlotOfACovariantBorrowedArray() {
        val borrowed = arrayOfNulls<String>(3)
        val body = ValueArgumentBody({ it }, listOf(
            IndexedValue(0, ValueArgument(false) { borrowed[1] = "changed"; Code(0) }),
            IndexedValue(1, ValueArgument(false) { Code(1) }),
            IndexedValue(2, ValueArgument(false) { Code(2) }),
        ))
        val captured = assertIs<Array<*>>(body(borrowed))
        assertEquals(listOf(Code(0), Code(1), Code(2)), captured.toList())
        assertContentEquals(arrayOf(null, "changed", null), borrowed)
        val intact = arrayOf<Any?>(Code(1), Code(2), Code(3))
        assertSame(intact, body(intact))
    }
}
