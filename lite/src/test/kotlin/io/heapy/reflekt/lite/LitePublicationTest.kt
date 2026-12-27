package io.heapy.reflekt.lite

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.IndexSink
import io.heapy.reflekt.index.ReflektIndex
import io.heapy.reflekt.index.installReflektIndex
import io.heapy.reflekt.model.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.reflect.typeOf
import kotlin.test.*
import kotlinx.reflect.lite.KCallable

class LitePublicationTest {
    private class Members {
        private fun hidden() = 42
        companion object { val secret = Members::hidden }
    }
    private class Constructed
    private class Named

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
            sink.addType(Named::class, "", "", null, 0, null) {
                named.pause()
                it.addAnyMethod(Named::class, "toString", FUNCTION_OPEN)
                it.complete(COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES)
            }
        }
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
    }

    @Test fun nameLookupPublishesOneIdentity() {
        named.verify { liteSingleMember(liteClass(Named::class.java), "toString") }
    }
}
