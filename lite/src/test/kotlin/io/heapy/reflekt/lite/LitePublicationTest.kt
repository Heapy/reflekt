package io.heapy.reflekt.lite

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.IndexSink
import io.heapy.reflekt.index.Lookup
import io.heapy.reflekt.index.indexedLookup
import io.heapy.reflekt.index.ReflektIndex
import io.heapy.reflekt.index.installReflektIndex
import io.heapy.reflekt.invocation.sharedProperty
import io.heapy.reflekt.model.*
import java.io.Serializable
import java.lang.reflect.InvocationTargetException
import java.util.RandomAccess
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.jvm.internal.FunctionReference
import kotlin.jvm.internal.Reflection
import kotlin.reflect.KDeclarationContainer
import kotlin.reflect.KFunction0
import kotlin.reflect.KFunction1
import kotlin.reflect.KProperty1
import kotlin.reflect.typeOf
import kotlin.test.*
import kotlinx.reflect.lite.KCallable

fun typedComplete() = 1
fun typedPartial() = 2
fun untypedComplete() = 3
fun untypedPartial() = 4

class LitePublicationTest {
    @Test fun packagesOnlyExposeCompleteRowsInOrderIncludingUntypedAndRepeatedFunctions() {
        val owner = Class.forName("io.heapy.reflekt.lite.LitePublicationTestKt")
        val tables = indexedLookup(owner).completeFacades
        val functions = tables.getValue(Reflection.getOrCreateKotlinPackage(owner))
        assertFailsWith<UnsupportedOperationException> { (functions as MutableList<*>).clear() }
        assertFailsWith<UnsupportedOperationException> { (tables as MutableMap<*, *>).clear() }
        assertNull(indexedPackage(Item::class.java))
        repeat(2) {
            assertSame(tables, indexedLookup(owner).completeFacades)
            val members = litePackage(owner).members
            assertEquals(listOf("typedComplete", "untypedComplete", "typedComplete"), members.map { it.name })
            assertEquals(listOf(1, 3, 1), members.map { it.call() })
            assertEquals(3, liteFunctionFromMethod(owner.getDeclaredMethod("untypedComplete"))?.call())
            assertNull(liteFunctionFromMethod(owner.getDeclaredMethod("typedPartial")))
        }
    }

    @Test fun inheritedProvidersRetryWithoutBorrowingOtherScopesOrReadingTheOwnerAgain() {
        val owner = Reflection.getOrCreateKotlinPackage(Item::class.java)
        val ref = object : FunctionReference(0) {
            var reads = 0
            override fun getSignature() = "custom()I"
            override fun getOwner(): KDeclarationContainer? = when (++reads) {
                1 -> null
                2 -> owner
                else -> error("owner read during discovery")
            }
        }
        var attempts = 0
        val provider = object : ReflektIndex {
            override fun formatVersion() = IndexFormat.VERSION
            override fun register(sink: IndexSink) {
                if (++attempts == 1) error("registration failed")
                sink.addFunction(ref, "", typeOf<() -> Int>(), {}, false, true)
            }
        }
        val scope = Lookup(listOf(provider), discoveryAnchor = null)
        assertEquals("registration failed", assertFailsWith<IllegalStateException> { scope.completeFacades }.message)
        val table = scope.completeFacades
        assertSame(ref, table.getValue(owner).single())
        assertTrue(Lookup(emptyList(), discoveryAnchor = null).completeFacades.isEmpty())
        assertSame(table, scope.completeFacades)
        assertEquals(2, ref.reads)
        assertEquals(2, attempts)
    }

    private class Members {
        private fun hidden() = 42
        companion object { val secret = Members::hidden }
    }
    private class Constructed
    private class Restricted private constructor() {
        companion object { val hidden = ::Restricted }
    }
    private class Mixed(val value: Int) {
        private constructor() : this(42)
        companion object { val hidden: KFunction0<Mixed> = ::Mixed }
    }
    private class Borrowed {
        var received: Array<out Any?>? = null
        fun sum(first: Int, second: Int, third: Int) = first + second + third
    }
    private class Named
    class Item(private val read: () -> String?) {
        var calls = 0
        val value: String? get() { calls++; return read() }
    }

    private class Gate {
        private val first = AtomicBoolean(true)
        private val entered = CountDownLatch(1)
        private val resume = CountDownLatch(1)

        fun pause() {
            if (first.getAndSet(false)) {
                entered.countDown()
                check(resume.await(10, SECONDS))
            }
        }

        fun verify(read: () -> KCallable<*>) {
            // A generated annotation can wait for an enum initializer that reads the same Lite class.
            val owner = FutureTask { read() }
            val initializer = FutureTask { read() }
            thread(isDaemon = true) { owner.run() }
            val winner = try {
                assertTrue(entered.await(5, SECONDS))
                thread(isDaemon = true) { initializer.run() }
                initializer.get(5, SECONDS)
            } finally {
                resume.countDown()
            }
            assertSame(winner, owner.get(5, SECONDS))
            assertSame(winner, read())
        }
    }

    private companion object : ReflektIndex {
        val members = Gate()
        val constructors = Gate()
        val named = Gate()

        init { installReflektIndex(this) }
        override fun formatVersion() = IndexFormat.VERSION
        override fun register(sink: IndexSink) {
            val functions = listOf(::typedComplete, ::typedPartial, ::untypedComplete, ::untypedPartial, ::typedComplete)
            for ((i, fn) in functions.withIndex()) {
                sink.addFunction(fn, "", typeOf<() -> Int>(), {
                    it.addPlain(fn, FUNCTION_PUBLIC, typeOf<Int>(), null, null) { fn() }
                }, typed = i != 2 && i != 3, completeFacade = i % 2 == 0)
            }
            ClassModifierCases.register(sink)
            sink.addType(Item::class, "", "", null, 0, null) { table ->
                fun property(name: String, visibility: Int) {
                    val ref = sharedProperty(Item::class, name, "getValue()Ljava/lang/String;") { item: Item -> item.value }
                    table.addShared(ref, visibility, typeOf<String?>(), typeOf<Item>(), null)
                    table.plainParameter(null, PARAMETER_INSTANCE)
                }
                property("value", FUNCTION_PUBLIC)
                property("hidden", FUNCTION_PRIVATE)
                table.complete(COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES)
            }
            sink.addType(Members::class, "", "", null, 0, null) {
                members.pause()
                it.addAnyMethod(Members::class, "toString", FUNCTION_OPEN)
                it.add(Members.secret, typeOf<(Members) -> Int>(), FUNCTION_PRIVATE, emptyList()) { args ->
                    Members.secret(args[0] as Members)
                }
                it.plainParameter(null, PARAMETER_INSTANCE)
                it.complete(COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES)
            }
            sink.addType(Constructed::class, "", "", null, 0, {
                constructors.pause()
                it.add(::Constructed, typeOf<() -> Constructed>(), FUNCTION_CONSTRUCTOR, emptyList()) { Constructed() }
                it.complete(COMPLETE_CONSTRUCTORS)
            }) {}
            sink.addType(Restricted::class, "", "", null, 0, null) {
                it.add(Restricted.hidden, typeOf<() -> Restricted>(), FUNCTION_CONSTRUCTOR or FUNCTION_PRIVATE,
                    emptyList()) { Restricted.hidden() }
                it.complete(COMPLETE_CONSTRUCTORS)
            }
            sink.addType(Mixed::class, "", "", null, 0, {
                val visible: KFunction1<Int, Mixed> = ::Mixed
                it.add(visible, typeOf<(Int) -> Mixed>(), FUNCTION_CONSTRUCTOR or FUNCTION_PUBLIC, emptyList()) { args ->
                    Mixed(args[0] as Int)
                }
                it.plainParameter("value", PARAMETER_VALUE)
                it.add(Mixed.hidden, typeOf<() -> Mixed>(), FUNCTION_CONSTRUCTOR or FUNCTION_PRIVATE, emptyList()) {
                    Mixed.hidden()
                }
                it.complete(COMPLETE_CONSTRUCTORS)
            }) {}
            sink.addType(Borrowed::class, "", "", null, 0, null) {
                it.add(Borrowed::sum, typeOf<(Borrowed, Int, Int, Int) -> Int>(), FUNCTION_PUBLIC, emptyList()) { args ->
                    val receiver = args[0] as Borrowed
                    receiver.received = args
                    receiver.sum(args[1] as Int, args[2] as Int, args[3] as Int)
                }
                it.plainParameter(null, PARAMETER_INSTANCE)
                it.plainParameter("first", PARAMETER_VALUE)
                it.plainParameter("second", PARAMETER_VALUE)
                it.plainParameter("third", PARAMETER_VALUE)
                it.complete(COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES)
            }
            sink.addType(Named::class, "", "", null, 0, null) {
                named.pause()
                it.addAnyMethod(Named::class, "toString", FUNCTION_OPEN)
                it.complete(COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES)
            }
        }
    }

    private fun property(name: String = "value") =
        assertIs<PropertyAdapter>(liteSingleMember(liteClass(Item::class.java), name))

    @Test fun classModifiersAgreeAcrossAdaptersWithoutLoadingDetails() = ClassModifierCases.verify()

    @Test fun positionalCallsValidateTheBorrowedJavaArrayWithoutCopyingIt() {
        val target = liteSingleMember(liteClass(Borrowed::class.java), "sum")
        val item = Borrowed()
        val args = arrayOf<Any?>(item, 1, 2, 3)
        assertEquals(6, JavaCaller.call(target, args))
        assertSame(args, item.received)
        item.received = null
        args[3] = "wrong"
        assertFailsWith<IllegalArgumentException> { JavaCaller.call(target, args) }
        assertNull(item.received)
    }

    @Test fun changingTheCallersArrayCannotTurnATargetFailureIntoAnArgumentError() {
        val cause = IllegalArgumentException()
        val args = arrayOfNulls<Any>(1)
        val item = Item { args[0] = 123; throw cause }
        args[0] = item
        val error = assertFailsWith<InvocationTargetException> { JavaCaller.call(property(), args) }
        assertSame(cause, error.cause)
        assertEquals(123, args[0])
        assertEquals(1, item.calls)
    }

    @Test fun aSharedReadChecksTheReceiverBeforeWrappingExceptions() {
        val handle = property()
        assertFailsWith<NullPointerException> { handle.get(null) }
        assertFailsWith<IllegalArgumentException> { handle.get(Any()) }
        val empty = Item { null }
        assertNull(handle.get(empty))
        assertEquals(1, empty.calls)
    }

    @Test fun aSharedReadPreservesTheTargetCauseAndCallsOnce() {
        val handle = property()
        for (cause in listOf(ClassCastException(), NullPointerException(), IllegalArgumentException(), IllegalStateException())) {
            val item = Item { throw cause }
            val error = assertFailsWith<InvocationTargetException> { handle.get(item) }
            assertSame(cause, error.cause)
            assertEquals(1, item.calls)
        }
        val unavailable = LinkageError()
        val item = Item { throw unavailable }
        assertSame(unavailable, assertFailsWith<InvocationTargetException> { handle(item) }.cause)
        assertEquals(1, item.calls)
    }

    @Test fun aSharedReferenceBehindAGrantCannotBypassAccess() {
        val item = Item { "secret" }
        val first = property("hidden")
        val second = property("hidden")
        assertFailsWith<IllegalAccessException> { first.get(item) }
        setLiteAccessible(first, true)
        assertEquals("secret", first.get(item))
        assertFailsWith<IllegalAccessException> { second.get(item) }
        setLiteAccessible(first, false)
        assertFailsWith<IllegalAccessException> { first.get(item) }
        assertEquals(1, item.calls)
    }

    @Test fun anExternalPropertyDoesNotSubstituteInvokeForGet() {
        val custom = object : KProperty1<Item, String?> by Item::value {
            override fun get(receiver: Item) = receiver.value
            override fun invoke(p1: Item): String = error("Called invoke instead of get")
        }
        val handle = PropertyAdapter(custom)
        val item = Item { "external" }
        assertEquals("external", handle.get(item))
        assertEquals("external", handle(item))
        assertEquals(2, item.calls)
        val cause = ClassCastException()
        assertSame(cause, assertFailsWith<ClassCastException> { handle.get(Item { throw cause }) })
    }

    @Test fun membersPublishOnlyPublicHandles() {
        val type = liteClass(Members::class.java)
        members.verify { type.members.single { it.name == "toString" } }
        val granted = liteSingleMember(type, "hidden")
        setLiteAccessible(granted, true)
        assertEquals(42, granted.call(Members()))
        for (other in listOf(liteSingleMember(type, "hidden"), type.members.single { it.name == "hidden" })) {
            assertFalse(liteAccessible(other))
            assertFailsWith<IllegalAccessException> { other.call(Members()) }
        }
        assertTrue(liteAccessible(granted))
    }

    @Test fun constructorsPublishOneIdentity() {
        constructors.verify { liteClass(Constructed::class.java).constructors.single() }
        val type = liteClass(Constructed::class.java)
        val published = type.constructors
        assertIs<RandomAccess>(published)
        assertIs<Serializable>(published)
        assertFailsWith<UnsupportedOperationException> { (published as MutableCollection).clear() }
        assertSame(published, type.constructors)
        assertIs<Constructed>(published.single().call())
    }

    @Test fun aSingleRestrictedConstructorStillGetsAnIndependentGrantOnEveryRead() {
        val type = liteClass(Restricted::class.java)
        val first = type.constructors.single()
        assertFailsWith<IllegalAccessException> { first.call() }
        setLiteAccessible(first, true)
        try {
            assertIs<Restricted>(first.call())
            val next = type.constructors.single()
            assertFalse(liteAccessible(next))
            assertFailsWith<IllegalAccessException> { next.call() }
            assertTrue(liteAccessible(first))
        } finally {
            setLiteAccessible(first, false)
        }
    }

    @Test fun mixedConstructorsReuseOnlyPublicHandles() {
        val type = liteClass(Mixed::class.java)
        val first = type.constructors
        assertIs<RandomAccess>(first)
        assertIs<Serializable>(first)
        assertFailsWith<UnsupportedOperationException> { (first as MutableCollection).clear() }
        val granted = first.single { it.parameters.isEmpty() }
        val visible = first.single { it.parameters.isNotEmpty() }
        assertFailsWith<IllegalAccessException> { granted.call() }
        setLiteAccessible(granted, true)
        assertEquals(42, granted.call().value)
        val second = type.constructors
        assertSame(visible, second.single { it.parameters.isNotEmpty() })
        assertEquals(7, visible.call(7).value)
        val isolated = second.single { it.parameters.isEmpty() }
        assertFalse(liteAccessible(isolated))
        assertFailsWith<IllegalAccessException> { isolated.call() }
        assertTrue(liteAccessible(granted))
        setLiteAccessible(granted, false)
        assertFailsWith<IllegalAccessException> { granted.call() }
    }

    @Test fun nameLookupPublishesOneIdentity() {
        named.verify { liteSingleMember(liteClass(Named::class.java), "toString") }
    }
}
