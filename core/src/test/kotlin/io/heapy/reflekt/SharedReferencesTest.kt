package io.heapy.reflekt

import io.heapy.reflekt.access.expose
import io.heapy.reflekt.model.*
import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.IndexSink
import io.heapy.reflekt.index.Lookup
import io.heapy.reflekt.index.ReflektIndex
import io.heapy.reflekt.invocation.SharedFunction
import io.heapy.reflekt.invocation.sharedFunction
import io.heapy.reflekt.invocation.sharedFunctionReference
import io.heapy.reflekt.invocation.sharedProperty
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.resolution.indexedCallable
import io.heapy.reflekt.resolution.resolveCallable
import kotlin.reflect.typeOf
import kotlin.test.*

class SharedReferencesTest {
    open class Parent {
        open fun number() = 1
        open fun sum(first: Int, second: Int) = first + second
    }
    class Child : Parent()

    @Test fun anAddedParentMethodBindsToItsInstalledBodyWithoutACompiledChildKey() {
        val source = buildMetadata {
            typeParameters(emptyList())
            addPlain(Parent::number, FUNCTION_DECLARED, typeOf<Int>(), typeOf<Parent>(), null) { 42 }
            plainParameter(null, PARAMETER_INSTANCE)
        }
        val child = MetadataBuilder().apply { supertypes(listOf(typeOf<Parent>())) }
            .buildFor(Child::class, ClassModifiers(CLASS_LINK_MEMBERS)) { source }
        val fn = child.functions.values.single()
        assertEquals(42, fn.call(Child()))
        assertEquals(42, assertIs<SharedFunction>(child.expose(fn.reference)).invoke(Child()))
    }

    @Test fun anAddedParentMethodWithTwoValueParametersIsCallableAsFunctionThree() {
        val source = buildMetadata {
            typeParameters(emptyList())
            add(Parent::sum, typeOf<(Parent, Int, Int) -> Int>(), FUNCTION_DECLARED, emptyList()) { args ->
                (args[0] as Parent).sum(args[1] as Int, args[2] as Int)
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("first", PARAMETER_VALUE)
            plainParameter("second", PARAMETER_VALUE)
        }
        val child = MetadataBuilder().apply { supertypes(listOf(typeOf<Parent>())) }
            .buildFor(Child::class, ClassModifiers(CLASS_LINK_MEMBERS)) { source }
        val fn = child.functions.values.single()
        assertEquals(42, fn.call(Child(), 2, 40))
        val handle = child.expose(fn.reference)
        val invoke = Function3::class.java.getMethod("invoke", Any::class.java, Any::class.java, Any::class.java)
        assertIs<Function3<*, *, *, *>>(handle)
        assertEquals(42, invoke.invoke(handle, Child(), 2, 40))
    }

    @Test fun aSharedReferenceRejectsAnyArityItCannotImplement() {
        for (invalid in listOf(-1, 3)) {
            assertFailsWith<IllegalArgumentException> {
                sharedFunctionReference(Parent::class, "sum", "sum(II)I", invalid)
            }
        }
    }

    @Test fun aReplacedInheritedDeclarationSuppliesTheTypedBodyAsWellAsCall() {
        val source = buildMetadata {
            typeParameters(emptyList())
            addPlain(Parent::number, FUNCTION_DECLARED, typeOf<Int>(), typeOf<Parent>(), null) { 42 }
            plainParameter(null, PARAMETER_INSTANCE)
        }
        val cached = sharedFunctionReference(Child::class, "number", "number()I", 1)
        val data = MetadataBuilder().apply {
            supertypes(listOf(typeOf<Parent>()))
            addPlain(cached, 0, typeOf<Int>(), typeOf<Child>(), null) { -1 }
            plainParameter(null, PARAMETER_INSTANCE)
        }.buildFor(Child::class, ClassModifiers(CLASS_LINK_MEMBERS)) { source }
        val function = data.functions.getValue(cached)
        assertSame(cached, function.reference)
        assertEquals(42, function.call(Child()))
        assertSame(function, indexedCallable(cached))
        assertEquals(42, assertIs<SharedFunction>(cached).invoke(Child()))
    }

    @Test fun anotherTableCannotRetargetAPublishedHandle() {
        val handle = sharedFunctionReference(Parent::class, "number", "number()I", 1)
        fun build(value: Int) = buildMetadata {
            addPlain(handle, FUNCTION_DECLARED, typeOf<Int>(), typeOf<Parent>(), null) { value }
            plainParameter(null, PARAMETER_INSTANCE)
        }
        val first = build(1)
        assertFailsWith<IllegalStateException> { build(2) }
        assertSame(first.functions.getValue(handle), indexedCallable(handle))
        assertEquals(1, assertIs<SharedFunction>(handle).invoke(Parent()))
    }

    @Test fun aGeneratedReferenceCannotUseItselfAsItsRawBody() {
        val handle = sharedFunctionReference(Parent::class, "number", "number()I", 1)
        assertFailsWith<IllegalArgumentException> {
            buildMetadata { addShared(handle, FUNCTION_DECLARED, typeOf<Int>(), typeOf<Parent>(), null) }
        }
    }

    class Empty
    class Item(val number: Int) {
        fun plus(delta: Int) = number + delta
    }

    @Test fun anEqualHandleAndAnIndependentLookupDoNotAcquireTheCanonicalTarget() {
        fun reference() = sharedFunction(Item::class, "plus", "plus(I)I", Item::plus) as SharedFunction
        val indexHandle = reference()
        val equivalent = reference()
        fun index(result: Int) = Lookup(listOf(object : ReflektIndex {
            override fun formatVersion() = IndexFormat.VERSION
            override fun register(sink: IndexSink) {
                sink.addType(Item::class, "", "", null, 0, null) { builder ->
                    builder.add(indexHandle, typeOf<(Item, Int) -> Int>(), 0, emptyList()) { result }
                }
            }
        }))
        assertEquals(indexHandle, equivalent)
        val first = index(1)
        val second = index(2)
        assertSame(first.resolveCallable(indexHandle), first.resolveCallable(equivalent))
        assertNotSame(first.resolveCallable(indexHandle), second.resolveCallable(indexHandle))
        assertNull(indexHandle.canonical)
        assertNull(equivalent.canonical)
        val target = buildMetadata {
            add(indexHandle, typeOf<(Item, Int) -> Int>(), 0, emptyList()) { 42 }
        }.functions.getValue(indexHandle)
        equivalent.link(target)
        assertNull(equivalent.canonical)
        indexHandle.link(target)
        assertSame(target, indexHandle.canonical)
        assertSame(target, indexedCallable(indexHandle))
    }

    @Test fun anOrdinaryInvokerCanReuseTheTypedBody() {
        val zero = sharedFunction(Empty::class, "<init>", "<init>()V", ::Empty)
        val one = sharedFunction(Item::class, "<init>", "<init>(I)V", ::Item)
        val two = sharedFunction(Item::class, "plus", "plus(I)I", Item::plus)
        val read = sharedProperty(Item::class, "number", "getNumber()I", Item::number)
        val functions = buildMetadata {
            addShared(zero, 0, typeOf<Empty>(), null, null)
            addShared(one, 0, typeOf<Item>(), typeOf<Int>(), null)
            plainParameter("number", PARAMETER_VALUE)
            addShared(two, 0, typeOf<Int>(), typeOf<Item>(), typeOf<Int>())
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("delta", PARAMETER_VALUE)
            addShared(read, 0, typeOf<Int>(), typeOf<Item>(), null)
            plainParameter(null, PARAMETER_INSTANCE)
        }.functions
        assertIs<Empty>(functions.getValue(zero).call())
        val item = assertIs<Item>(functions.getValue(one).call(42))
        val method = functions.getValue(two)
        assertEquals(51, method.call(item, 9))
        assertEquals(47, method.callBy(mapOf(method.parameters[0] to item, method.parameters[1] to 5)))
        assertEquals(42, functions.getValue(read).call(item))
        assertFailsWith<IllegalArgumentException> { method.call(item) }
        assertFailsWith<IllegalArgumentException> { method.callBy(emptyMap()) }
        assertFailsWith<IllegalArgumentException> {
            buildMetadata { addShared(Item::plus, 0, typeOf<Int>(), typeOf<Item>(), typeOf<Int>()) }
        }
    }

    @Suppress("UNCHECKED_CAST")
    @Test fun sharingPreservesIdentityAndTypedInvocation() {
        val zero = sharedFunction(Empty::class, "<init>", "<init>()V", ::Empty)
        val one = sharedFunction(Item::class, "<init>", "<init>(I)V", ::Item)
        val two = sharedFunction(Item::class, "plus", "plus(I)I", Item::plus)
        val read = sharedProperty(Item::class, "number", "getNumber()I", Item::number)
        for ((origin, handle) in listOf(::Empty to zero, ::Item to one, Item::plus to two, Item::number to read)) {
            assertEquals(origin, handle)
            assertEquals(handle, origin)
            assertEquals(origin.hashCode(), handle.hashCode())
        }
        assertIs<Empty>((zero as () -> Empty)())
        val item = (one as (Int) -> Item)(5)
        assertEquals(12, (two as (Item, Int) -> Int)(item, 7))
        assertEquals(5, (read as (Item) -> Int)(item))
        assertFailsWith<ClassCastException> { (two as (String, Int) -> Int)("wrong", 0) }
    }
}
