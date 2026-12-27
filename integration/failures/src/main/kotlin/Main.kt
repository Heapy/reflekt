package injected

import io.heapy.reflekt.Reflekt
import io.heapy.reflekt.index.lookup
import java.util.ServiceConfigurationError
import kotlin.reflect.full.createInstance

private inline fun <reified T : Throwable> failed(block: () -> Any?): T {
    val error = runCatching { block() }.exceptionOrNull()
    check(error is T) { "Expected ${T::class.java.name}, got $error" }
    return error
}

private fun healthy() {
    check(Reflekt.findClass("injected.Healthy") == Healthy::class)
    val entry = checkNotNull(lookup.entry(Healthy::class))
    check(lookup.entry(Healthy::class) === entry)
    check(entry.type == Healthy::class)
}

private fun retry() {
    healthy()
    if (State.mode == "fail") {
        check(failed<LinkageError> { lookup.entry(Retry::class) } === State.error)
    } else {
        check(failed<IllegalStateException> { lookup.all }.message == "Recursive Reflekt initialization")
    }
    check(State.attempts == 1)
    healthy()
    val winner = checkNotNull(lookup.entry(Retry::class))
    check(lookup.entry(Partial::class) == null)
    check(lookup.all.types[Retry::class] === winner)
    check(Partial::class !in lookup.all.types)
    check(State.attempts == 2)
}

fun main() {
    when (State.mode) {
        "normal", "duplicate" -> {
            healthy()
            check(lookup.entry(Retry::class) != null)
            check(lookup.all.types.keys.count { it == Retry::class } == 1)
            check(State.attempts == 1 && State.providers == 1)
        }
        "missingService" -> {
            check(Reflekt.findClass("injected.Healthy") == null)
            check(lookup.all.types.isEmpty())
        }
        "missingProvider" -> {
            val error = failed<ServiceConfigurationError> { lookup.all }
            check("injected.Absent" in error.message.orEmpty())
        }
        "staleDirectory", "staleFile" -> {
            if (State.mode == "staleFile") healthy()
            val error = failed<IllegalArgumentException> { lookup.entry(Retry::class) }
            check("-1" in error.message.orEmpty() && "rebuild" in error.message.orEmpty())
            check(State.attempts == 0)
            if (State.mode == "staleFile") healthy()
        }
        "partialJar" -> {
            healthy()
            val error = failed<NoClassDefFoundError> { lookup.entry(Detached::class) }
            check(error.cause is ClassNotFoundException && "ReflektIndex_" in error.message.orEmpty())
            healthy()
        }
        "optional" -> {
            healthy()
            check(Reflekt.findClass("injected.Unavailable") == null)
            check(Reflekt.findClass("injected.NextDoor") == NextDoor::class)
            check(lookup.all.types[NextDoor::class] === lookup.entry(NextDoor::class))
        }
        "fail", "recursive" -> retry()
        "initializer" -> {
            healthy()
            val failure = failed<ExceptionInInitializerError> { Explosive::class.createInstance() }
            check(failure.cause === State.initial)
            failed<NoClassDefFoundError> { Explosive::class.createInstance() }
            healthy()
        }
        else -> error("Unknown failure")
    }
    println("observed ${State.mode}")
}
