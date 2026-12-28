package stress

import io.heapy.reflekt.index.indexedEntry
import io.heapy.reflekt.index.lookup
import java.io.File
import java.net.URL
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.reflect.jvm.isAccessible
import kotlinx.reflect.lite.full.isAccessible as liteAccessible
import kotlinx.reflect.lite.jvm.kotlin as asLite

fun <T> ExecutorService.race(count: Int, block: (Int, CyclicBarrier) -> T): List<T> {
    val gate = CyclicBarrier(count)
    return List(count) { actor -> submit<T> { block(actor, gate) } }.map { it.get(20, SECONDS) }
}

private fun ExecutorService.raceLoaders(jar: URL): Pending<ClassLoader> {
    val pending = Pending<ClassLoader>("concurrent-loader")
    val loaders = List(2) { child(jar).also(pending::track) }
    try {
        val entries = race(4) { actor, gate ->
            val loader = loaders[actor % 2]
            gate.await(10, SECONDS)
            val first = inspect(loader, "first$actor", actor >= 2)
            // Close only after loading every class needed by a warm call.
            gate.await(10, SECONDS)
            if (actor < 2) loader.close()
            else check(inspect(loader, "during$actor", false) === first)
            gate.await(10, SECONDS)
            check(inspect(loader, "after$actor", true) === first)
            first
        }
        check(entries[0] === entries[2] && entries[1] === entries[3])
        check(entries[0] !== entries[1])
        for (i in loaders.indices) withContextLoader(loaders[1 - i]) {
            val own = entries[i]
            val peer = entries[1 - i]
            check(lookup.find(NAME) == peer.type && lookup.entry(own.type) == null)
            check(indexedEntry(own.type) === own)
            verifyPackage(own.type)
            val member = own.type.members.single { it.name == "echo" }
            val wrong = peer.type.constructors.single().call("wrong")
            check(runCatching { member.call(wrong, "x") }.exceptionOrNull() is IllegalArgumentException)
        }
        check(lookup.find(NAME) == null)
        return pending
    } finally {
        loaders.forEach { it.close() }
    }
}

class Locker {
    private fun read() = 42
}

private fun <T : Any> ExecutorService.raceAccess(
    handle: () -> T,
    grant: (T, Boolean) -> Unit,
    enabled: (T) -> Boolean,
    invoke: (T) -> Any?,
) {
    val handles = List(2) { handle() }
    check(handles[0] == handles[1] && handles[0] !== handles[1])
    race(2) { actor, gate ->
        val own = handles[actor]
        repeat(256) { i ->
            val expected = i % 2 == actor
            gate.await(10, SECONDS)
            grant(own, expected)
            gate.await(10, SECONDS)
            check(enabled(own) == expected && enabled(handles[1 - actor]) != expected)
            if (expected) check(invoke(own) == 42)
            else check(runCatching { invoke(own) }.exceptionOrNull() is IllegalAccessException)
        }
    }
    check(!enabled(handle()))

    val shared = handles.first()
    val peer = handle()
    check(shared == peer && shared !== peer)
    race(2) { actor, gate ->
        repeat(128) { i ->
            val expected = i % 2 == 0
            if (actor == 0) grant(shared, expected)
            gate.await(10, SECONDS)
            check(enabled(shared) == expected && !enabled(peer))
            if (expected) check(invoke(shared) == 42)
            else check(runCatching { invoke(shared) }.exceptionOrNull() is IllegalAccessException)
            gate.await(10, SECONDS)
        }
    }
}

fun main(args: Array<String>) = withWorkers(4) {
    val jar = File(args.single()).toURI().toURL()
    // The following round must recover after the last two loader scopes were reclaimed.
    repeat(32) { raceLoaders(jar).await() }
    println("loader races=32 reclaimed=64")
    val owner = Locker()
    raceAccess(
        { owner::class.members.single { it.name == "read" } },
        { handle, grant -> handle.isAccessible = grant }, { it.isAccessible }, { it.call(owner) },
    )
    raceAccess(
        { owner.javaClass.asLite.members.single { it.name == "read" } },
        { handle, grant -> handle.liteAccessible = grant }, { it.liteAccessible }, { it.call(owner) },
    )
    println("access kotlin=256 lite=256")
    println("shared access kotlin=128 lite=128")
    raceSuspensions()
}
