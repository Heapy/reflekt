package io.heapy.reflekt

import io.heapy.reflekt.metadata.linking.buildFor
import io.heapy.reflekt.access.expose
import io.heapy.reflekt.model.*
import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.IndexSink
import io.heapy.reflekt.index.Lookup
import io.heapy.reflekt.index.ReflektIndex
import io.heapy.reflekt.invocation.PairInvoker
import io.heapy.reflekt.invocation.SharedFunction
import io.heapy.reflekt.invocation.sharedFunctionReference
import io.heapy.reflekt.invocation.sharedProperty
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.resolution.indexedAccessible
import io.heapy.reflekt.resolution.indexedCallable
import io.heapy.reflekt.resolution.setIndexedAccessible
import io.heapy.reflekt.resolution.resolveCallable
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.NotSerializableException
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.io.ObjectStreamClass
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.reflect.KCallable
import kotlin.reflect.typeOf
import kotlin.test.*

class SharedReferencesTest {
    open class Parent {
        open fun number() = 1
        open fun plus(delta: Int) = delta + 1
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
            .buildFor(Child::class, linkingClass(CLASS_LINK_MEMBERS)) { source }.linkShared()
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
            .buildFor(Child::class, linkingClass(CLASS_LINK_MEMBERS)) { source }.linkShared()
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
        }.buildFor(Child::class, linkingClass(CLASS_LINK_MEMBERS)) { source }.linkShared()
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
        }.linkShared()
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
        fun reference() = sharedFunctionReference(Item::class, "plus", "plus(I)I", 2) as SharedFunction
        val indexHandle = reference()
        val equivalent = reference()
        fun index(result: Int) = Lookup(listOf(object : ReflektIndex {
            override fun formatVersion() = IndexFormat.VERSION
            override fun register(sink: IndexSink) {
                sink.addType(Item::class, "", "", null, 0, null) { builder ->
                    builder.add(reference(), typeOf<(Item, Int) -> Int>(), 0, emptyList()) { result }
                    builder.plainParameter(null, PARAMETER_INSTANCE)
                    builder.plainParameter("delta", PARAMETER_VALUE)
                }
            }
        }))
        assertEquals(indexHandle, equivalent)
        val first = index(1)
        val second = index(2)
        assertSame(first.resolveCallable(indexHandle), first.resolveCallable(equivalent))
        assertNotSame(first.resolveCallable(indexHandle), second.resolveCallable(indexHandle))
        assertEquals(1, first.resolveCallable(indexHandle)?.call(Item(0), 0))
        assertEquals(2, second.resolveCallable(indexHandle)?.call(Item(0), 0))
        assertNull(indexHandle.canonical)
        assertNull(equivalent.canonical)
        val target = buildMetadata {
            add(indexHandle, typeOf<(Item, Int) -> Int>(), 0, emptyList()) { 42 }
        }.linkShared().functions.getValue(indexHandle)
        equivalent.link(target)
        assertNull(equivalent.canonical)
        indexHandle.link(target)
        assertSame(target, indexHandle.canonical)
        assertSame(target, indexedCallable(indexHandle))
    }

    @Test fun restrictedHandlesRequireTheirOwnGrantForTypedAndReflectiveDispatch() {
        for (access in listOf(FUNCTION_PRIVATE, FUNCTION_PROTECTED)) for (paired in listOf(false, true)) {
            val handle = sharedFunctionReference(Item::class, "plus", "plus(I)I", 2)
            var calls = 0
            fun publish(flags: Int) = buildMetadata {
                val body: (Array<out Any?>) -> Any? = if (paired) PairInvoker { _, _ -> ++calls } else { _ -> ++calls }
                addPlain(handle, flags, typeOf<Int>(), typeOf<Item>(), typeOf<Int>(), body)
                plainParameter(null, PARAMETER_INSTANCE)
                plainParameter("delta", PARAMETER_VALUE)
            }.linkShared()
            val table = publish(access)
            val item = Item(40)
            val first = table.expose(handle)
            val second = table.expose(handle)
            setIndexedAccessible(first, true)
            assertEquals(1, first.call(item, 2))
            assertFailsWith<IllegalAccessException> { second.call(item, 2) }
            val typed = assertIs<SharedFunction>(handle)
            assertFailsWith<IllegalAccessException> { typed.invoke(item, 2) }
            val resolved = indexedCallable(handle)
            assertSame(resolved, indexedCallable(handle))
            assertFalse(indexedAccessible(handle))
            assertFailsWith<IllegalAccessException> { resolved.call(item, 2) }
            assertFailsWith<IllegalAccessException> { typed.invoke(item, 2) }
            assertEquals(1, calls)
            setIndexedAccessible(handle, true)
            assertEquals(2, typed.invoke(item, 2))
            assertEquals(3, resolved.call(item, 2))
            assertFailsWith<IllegalAccessException> { second.call(item, 2) }
            assertFailsWith<IllegalStateException> { publish(FUNCTION_PUBLIC) }
            setIndexedAccessible(handle, false)
            assertFailsWith<IllegalAccessException> { typed.invoke(item, 2) }
            assertFailsWith<IllegalAccessException> { resolved.call(item, 2) }
            assertEquals(3, calls)
        }
    }

    @Test fun firstResolutionPublishesOneCheckedHandleAcrossThreads() {
        val handle = sharedFunctionReference(Parent::class, "number", "number()I", 1)
        buildMetadata {
            addPlain(handle, FUNCTION_PRIVATE, typeOf<Int>(), typeOf<Parent>(), null) { 42 }
            plainParameter(null, PARAMETER_INSTANCE)
        }.linkShared()
        val start = CyclicBarrier(8)
        val workers = Executors.newFixedThreadPool(start.parties)
        val receiver = Parent()
        try {
            val tasks = List(start.parties) {
                workers.submit<KCallable<*>> {
                    start.await(10, TimeUnit.SECONDS)
                    val target = indexedCallable(handle)
                    assertFailsWith<IllegalAccessException> { target.call(receiver) }
                    target
                }
            }
            val installed = tasks.first().get(10, TimeUnit.SECONDS)
            for (task in tasks) assertSame(installed, task.get(10, TimeUnit.SECONDS))
            val args = mapOf(installed.parameters.single() to receiver)
            setIndexedAccessible(installed, true)
            assertTrue(indexedAccessible(handle))
            assertEquals(42, installed.callBy(args))
            setIndexedAccessible(handle, false)
            assertFailsWith<IllegalAccessException> { installed.callBy(args) }
        } finally {
            workers.shutdownNow()
        }
    }

    @Test fun typedPairsSkipTheArrayAdapterOnTheSameInstalledBody() {
        val handle = sharedFunctionReference(Item::class, "plus", "plus(I)I", 2) as SharedFunction
        var arrays = 0
        var calls = 0
        val body = object : PairInvoker {
            override fun invoke(args: Array<out Any?>): Any? {
                arrays++
                return super.invoke(args)
            }
            override fun invokePair(first: Any?, second: Any?): Any {
                calls++
                return (first as Item).plus(second as Int)
            }
        }
        val method = buildMetadata {
            addPlain(handle, 0, typeOf<Int>(), typeOf<Item>(), typeOf<Int>(), body)
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("delta", PARAMETER_VALUE)
        }.linkShared().functions.getValue(handle)
        assertSame(body, method.body)
        val pair = handle.javaClass.getDeclaredField("pair").apply { isAccessible = true }
        assertSame(body, pair.get(handle))
        val item = Item(40)
        assertEquals(42, handle.invoke(item, 2))
        assertEquals(0, arrays)
        assertEquals(42, method.call(item, 2))
        assertEquals(42, method.callBy(mapOf(method.parameters[0] to item, method.parameters[1] to 2)))
        assertEquals(2, arrays)
        assertEquals(3, calls)
    }

    @Test fun aMalformedPairCannotBypassTheBinderArityCheck() {
        val handle = sharedFunctionReference(Item::class, "plus", "plus(I)I", 2) as SharedFunction
        assertFailsWith<IllegalArgumentException> {
            buildMetadata {
                addPlain(handle, 0, typeOf<Int>(), typeOf<Item>(), typeOf<Int>(), PairInvoker { _, _ -> 42 })
                plainParameter(null, PARAMETER_INSTANCE)
            }
        }
        assertNull(handle.canonical)
    }

    @Test fun aReplacedInheritedPairUsesOnlyTheInstalledBody() {
        val installed = PairInvoker { first, second -> (first as Parent).plus(second as Int) }
        val parent = buildMetadata {
            typeParameters(emptyList())
            addPlain(Parent::plus, FUNCTION_DECLARED, typeOf<Int>(), typeOf<Parent>(), typeOf<Int>(), installed)
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("delta", PARAMETER_VALUE)
        }
        val handle = sharedFunctionReference(Child::class, "plus", "plus(I)I", 2) as SharedFunction
        val child = MetadataBuilder().apply {
            supertypes(listOf(typeOf<Parent>()))
            addPlain(handle, 0, typeOf<Int>(), typeOf<Child>(), typeOf<Int>(), PairInvoker { _, _ -> error("stale") })
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("delta", PARAMETER_VALUE)
        }.buildFor(Child::class, linkingClass(CLASS_LINK_MEMBERS)) { parent }
        assertNull(handle.canonical)
        child.linkShared()
        val method = child.functions.getValue(handle)
        assertSame(installed, method.body)
        assertSame(method, indexedCallable(handle))
        assertEquals(42, handle.invoke(Child(), 41))
        assertEquals(42, method.call(Child(), 41))
    }

    @Test fun concurrentBuildersCannotSplitTypedAndReflectiveDispatch() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(32) {
                val handle = sharedFunctionReference(Item::class, "plus", "plus(I)I", 2) as SharedFunction
                val start = CountDownLatch(2)
                val candidates = (1..2).map { id ->
                    val body = PairInvoker { _, _ -> id }
                    pool.submit {
                        start.countDown()
                        start.await()
                        buildMetadata {
                            addPlain(handle, 0, typeOf<Int>(), typeOf<Item>(), typeOf<Int>(), body)
                            plainParameter(null, PARAMETER_INSTANCE)
                            plainParameter("delta", PARAMETER_VALUE)
                        }.linkShared()
                    }
                }
                val results = candidates.map { runCatching { it.get() } }
                val winner = results.indices.single { results[it].isSuccess } + 1
                assertIs<IllegalStateException>(results.single { it.isFailure }.exceptionOrNull()?.cause)
                val method = assertNotNull(handle.canonical)
                assertSame(method, indexedCallable(handle))
                assertEquals(winner, method.call(Item(0), 0))
                assertEquals(winner, handle.invoke(Item(0), 0))
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun aLinkedReferenceHasNoSecondInvokerSlot() {
        assertFalse(SharedFunction::class.java.declaredFields.any { it.type == Function1::class.java })
    }

    private class References {
        val zero = sharedFunctionReference(Empty::class, "<init>", "<init>()V", 0)
        val one = sharedFunctionReference(Item::class, "<init>", "<init>(I)V", 1)
        val two = sharedFunctionReference(Item::class, "plus", "plus(I)I", 2)
        val read = sharedProperty(Item::class, "number", "getNumber()I", Item::number)
        val functions = buildMetadata {
            addPlain(zero, FUNCTION_CONSTRUCTOR, typeOf<Empty>(), null, null) { Empty() }
            addPlain(one, FUNCTION_CONSTRUCTOR, typeOf<Item>(), typeOf<Int>(), null) { Item(it[0] as Int) }
            plainParameter("number", PARAMETER_VALUE)
            addPlain(two, 0, typeOf<Int>(), typeOf<Item>(), typeOf<Int>()) { args ->
                (args[0] as Item).plus(args[1] as Int)
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("delta", PARAMETER_VALUE)
            addShared(read, 0, typeOf<Int>(), typeOf<Item>(), null)
            plainParameter(null, PARAMETER_INSTANCE)
        }.linkShared().functions
    }

    private class LegacyFunction(@JvmField val declaringClass: Class<*>) :
        FunctionReferenceImpl(2, declaringClass, "plus", "plus(I)I", 0)

    @Test fun readingALegacyHandleCannotRestoreAnUnlinkedFunction() {
        val target = SharedFunction::class.java
        val bytes = ByteArrayOutputStream()
        // Serialize the old field layout with the current UID so readResolve must reject the linkless handle.
        object : ObjectOutputStream(bytes) {
            override fun writeClassDescriptor(desc: ObjectStreamClass) {
                val legacy = desc.forClass() === LegacyFunction::class.java
                super.writeClassDescriptor(if (legacy) ObjectStreamClass.lookup(target) else desc)
            }
        }.use { it.writeObject(LegacyFunction(Item::class.java)) }

        val failure = assertFailsWith<NotSerializableException> {
            ObjectInputStream(ByteArrayInputStream(bytes.toByteArray())).use { it.readObject() }
        }
        assertEquals(target.name, failure.message)
    }

    @Test fun serializingAHandleCannotDetachItFromItsInvocationTarget(): Unit = with(References()) {
        for (reference in listOf(zero, one, two)) {
            val rejected = assertFailsWith<NotSerializableException> {
                ObjectOutputStream(ByteArrayOutputStream()).use { it.writeObject(reference) }
            }
            assertEquals(reference.javaClass.name, rejected.message)
            assertSame(functions.getValue(reference), indexedCallable(reference))
        }
        assertEquals(12, assertIs<SharedFunction>(two).invoke(Item(5), 7))
    }

    @Test fun typedAndOrdinaryInvokersUseTheSameInstalledBody(): Unit = with(References()) {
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
    @Test fun sharingPreservesIdentityAndTypedInvocation(): Unit = with(References()) {
        for ((origin, handle) in listOf(::Empty to zero, ::Item to one, Item::plus to two, Item::number to read)) {
            assertEquals(origin, handle)
            assertEquals(handle, origin)
            assertEquals(origin.hashCode(), handle.hashCode())
        }
        assertIs<Empty>((zero as () -> Empty)())
        val item = (one as (Int) -> Item)(5)
        assertEquals(12, (two as (Item, Int) -> Int)(item, 7))
        assertEquals(5, (read as (Item) -> Int)(item))
        assertFailsWith<ClassCastException> { (Item::plus as (String, Int) -> Int)("wrong", 0) }
        assertFailsWith<IllegalArgumentException> { (two as (String, Int) -> Int)("wrong", 0) }
    }
}
