package io.heapy.reflekt

import io.heapy.reflekt.access.readMember
import io.heapy.reflekt.invocation.InvocationView
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.FUNCTION_DECLARED
import io.heapy.reflekt.model.PARAMETER_INSTANCE
import java.util.IdentityHashMap
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.reflect.KParameter
import kotlin.reflect.typeOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class AccessorPublicationTest {
    private class Subject(val answer: Int)

    @Test fun racingGetterReadsPublishOneSetOfNamedArgumentKeys() {
        val reference = Subject::answer
        val target = buildMetadata {
            addPlain(reference, FUNCTION_DECLARED, typeOf<Int>(), typeOf<Subject>(), null) {
                (it.single() as Subject).answer
            }
            plainParameter(null, PARAMETER_INSTANCE)
        }.functions.getValue(reference)
        val bothReading = CyclicBarrier(2)
        val reads = AtomicInteger()
        val concurrent = object : InvocationView() {
            override val declaration = target
            override val parameters: List<KParameter> get() {
                check(reads.incrementAndGet() <= 2) { "A warm getter reentered the parameter provider" }
                bothReading.await(10, TimeUnit.SECONDS)
                return target.parameters
            }
        }
        val getter = readMember(reference, concurrent)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val requests = List(2) { pool.submit<List<KParameter>> { getter.parameters } }
            val results = requests.map { it.get(15, TimeUnit.SECONDS) }
            for (keys in results) {
                val args = IdentityHashMap<KParameter, Any?>()
                args[keys.single()] = Subject(42)
                assertEquals(42, getter.callBy(args))
                assertSame(keys, getter.parameters)
            }
        } finally {
            pool.shutdownNow()
        }
    }
}
