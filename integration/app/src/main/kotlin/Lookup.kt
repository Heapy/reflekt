package demo

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.reflect.*
import kotlin.reflect.full.*
import kotlin.reflect.jvm.isAccessible

class PublicApi(val number: Int) {
    fun plus(delta: Int) = number + delta
}

class SecretApi private constructor(val value: String) {
    var count: Int = 0
        private set
    private fun read() = value
}

@Suppress("UNCHECKED_CAST")
fun repeatedLookup(public: KClass<PublicApi>, restricted: KClass<SecretApi>) {
    val threads = Executors.newFixedThreadPool(8)
    val start = CountDownLatch(1)
    try {
        val results = List(8) {
            threads.submit<Pair<Collection<KCallable<*>>, Collection<KFunction<PublicApi>>>> {
                start.await()
                public.members to public.constructors
            }
        }
        start.countDown()
        val (members, constructors) = results.first().get()
        for (result in results) {
            val (otherMembers, otherConstructors) = result.get()
            check(otherMembers === members && otherConstructors === constructors)
        }
        check(runCatching { (members as MutableCollection<KCallable<*>>).clear() }.isFailure)
        check(runCatching { (constructors as MutableCollection<KFunction<PublicApi>>).clear() }.isFailure)
        check(public.declaredMemberProperties.single().name == "number")
        val item = public.constructors.single().call(42)
        check(public.members.single { it.name == "plus" }.call(item, 1) == 43)
    } finally {
        threads.shutdownNow()
    }

    val ctor = restricted.constructors.single()
    ctor.isAccessible = true
    val item = ctor.call("ok")
    val read = restricted.members.single { it.name == "read" }
    read.isAccessible = true
    check(read.call(item) == "ok")
    val count = restricted.memberProperties.single { it.name == "count" } as KMutableProperty1<SecretApi, Int>
    count.isAccessible = true
    count.set(item, 1)
    check(count.get(item) == 1)
    check(runCatching { restricted.constructors.single().call("no") }.exceptionOrNull() is IllegalAccessException)
    check(runCatching { restricted.members.single { it.name == "read" }.call(item) }.exceptionOrNull() is IllegalAccessException)
    val other = restricted.memberProperties.single { it.name == "count" } as KMutableProperty1<SecretApi, Int>
    check(runCatching { other.set(item, 2) }.exceptionOrNull() is IllegalAccessException)
}
