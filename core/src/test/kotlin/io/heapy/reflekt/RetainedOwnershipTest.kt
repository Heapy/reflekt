package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.resolveCallable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.concurrent.thread
import kotlin.jvm.internal.CallableReference
import kotlin.reflect.typeOf
import kotlin.test.*

private fun publishedTop(): Int = 0

class RetainedOwnershipTest {
    private class Owner { fun plus(delta: Int): Int = delta }

    private fun handle() = sharedFunctionReference(Owner::class, "plus", "plus(I)I", 2) as SharedFunction

    private fun MetadataBuilder.addMember(ref: SharedFunction, id: Int) {
        addPlain(ref, FUNCTION_PUBLIC, typeOf<Int>(), typeOf<Owner>(), typeOf<Int>(),
            PairInvoker { _, delta -> id + (delta as Int) })
        plainParameter(null, PARAMETER_INSTANCE)
        plainParameter("delta", PARAMETER_VALUE)
    }

    @Test fun aReentrantTopLevelReaderKeepsTheWinningTarget() = topLevel { read -> read() }

    @Test fun aCompetingTopLevelReaderKeepsTheWinningTarget() = topLevel { read ->
        val task = FutureTask { read() }
        thread(isDaemon = true) { task.run() }
        task.get(5, SECONDS)
    }

    private fun topLevel(other: (() -> Any?) -> Any?) {
        val retained = handle()
        val key = ::publishedTop
        var builds = 0
        var nested: Any? = null
        lateinit var lookup: Lookup
        fun read() = lookup.resolveCallable(key as CallableReference)
        val provider = object : ReflektIndex {
            override fun formatVersion(): Int = IndexFormat.VERSION
            override fun register(sink: IndexSink) {
                sink.addFunction(key, "", typeOf<() -> Int>(), { builder ->
                    val id = ++builds
                    if (id == 1) nested = other(::read)
                    builder.add(key, typeOf<() -> Int>(), FUNCTION_PUBLIC, emptyList()) { id }
                    builder.addMember(retained, id)
                }, true, true)
            }
        }
        lookup = Lookup(listOf(provider))
        val top = assertNotNull(read())
        assertSame(nested, top)
        assertSame(top, read())
        assertEquals(2, top.call())
        assertEquals(42, retained.invoke(Owner(), 40))
    }

    private fun entry(retained: SharedFunction, id: Int) = Lookup(listOf(object : ReflektIndex {
        override fun formatVersion() = IndexFormat.VERSION
        override fun register(sink: IndexSink) = sink.addType(Owner::class, "", "", null, 0, null) { table ->
            table.addMember(retained, id)
        }
    })).entry(Owner::class)!!

    @Test fun aSecondRegistryCannotRetargetARetainedMember() {
        for (first in 0..1) {
            val retained = handle()
            val entries = List(2) { entry(retained, it) }
            val winner = entries[first].details.functions.getValue(retained)
            repeat(2) {
                val failure = assertFailsWith<IllegalStateException> { entries[1 - first].details }
                assertContains(failure.message.orEmpty(), "one metadata table")
                assertSame(winner, retained.canonical)
                assertEquals(40 + first, retained.invoke(Owner(), 40))
            }
        }
    }

    @Test fun separateHandlesForTheSameMemberStayIndependent() {
        val left = handle()
        val right = handle()
        assertEquals(left, right)
        assertSame(entry(left, 1).details.functions.getValue(left), left.canonical)
        assertSame(entry(right, 2).details.functions.getValue(right), right.canonical)
        assertEquals(41, left.invoke(Owner(), 40))
        assertEquals(42, right.invoke(Owner(), 40))
    }
}
