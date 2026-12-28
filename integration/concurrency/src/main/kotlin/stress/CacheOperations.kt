package stress

import io.heapy.reflekt.index.CallableCache
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.FUNCTION_PUBLIC
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.reflect.typeOf
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param

private const val SLOTS = 6

private class Handles {
    private fun reference(i: Int) = FunctionReferenceImpl(0, javaClass, "item$i", "item$i()I", 0)
    private fun sample() = 0

    val canonical = List(SLOTS, ::reference)
    val duplicate = List(SLOTS, ::reference)
    val bound = this::sample
    private val declarations = buildMetadata {
        canonical.forEach { ref ->
            add(ref, typeOf<() -> Int>(), FUNCTION_PUBLIC, emptyList()) { 0 }
        }
        add(bound, typeOf<() -> Int>(), FUNCTION_PUBLIC, emptyList()) { 0 }
    }.linkShared().functions
    val targets = canonical.map(declarations::getValue)
    val boundTarget = declarations.getValue(bound)
}

@Param(name = "slot", gen = IntGen::class, conf = "0:5")
class CacheOperations {
    private val cache = CallableCache()
    private val handles = Handles()

    @Operation(params = ["slot"])
    fun store(i: Int) {
        cache.remember(handles.canonical[i], handles.targets[i], CallableReference.NO_RECEIVER)
    }

    @Operation(params = ["slot"])
    fun read(i: Int): Int {
        val target = cache[handles.canonical[i]] ?: return -1
        return if (target === handles.targets[i]) i else -2
    }

    @Operation(params = ["slot"])
    fun duplicate(i: Int): Int {
        val other = handles.duplicate[i]
        cache.remember(other, handles.targets[i], CallableReference.NO_RECEIVER)
        return if (cache[other] == null) read(i) else -2
    }

    @Operation
    fun bound(): Boolean {
        val ref = handles.bound as CallableReference
        cache.remember(ref, handles.boundTarget, ref.boundReceiver)
        return cache[ref] != null
    }
}

class CacheModel {
    private val present = BooleanArray(SLOTS)
    fun store(i: Int) { present[i] = true }
    fun read(i: Int) = if (present[i]) i else -1
    fun duplicate(i: Int) = read(i)
    fun bound() = false
}

fun main() {
    val handles = Handles()
    check(handles.duplicate == handles.canonical && handles.duplicate[0] !== handles.canonical[0])
    for (controlled in listOf(true, false)) {
        val settings = LincheckSettings().apply {
            if (controlled) modelChecking() else stress()
            scenarioGeneration {
                sequentialSpecification = CacheModel::class.java
                randomScenarios = 20
                invocationsPerScenario = if (controlled) 100 else 1_000
                operationsBefore = 2
                threads = 2
                operationsPerThread = 3
                operationsAfter = 2
                // Cover both linear-to-hashed and hashed-to-larger growth under contention.
                for (filled in listOf(2, 4)) addCustomScenario {
                    initial { repeat(filled) { actor(CacheOperations::store, it) } }
                    parallel {
                        thread {
                            actor(CacheOperations::store, filled)
                            actor(CacheOperations::read, filled + 1)
                        }
                        thread {
                            actor(CacheOperations::read, filled - 1)
                            actor(CacheOperations::store, filled + 1)
                            actor(CacheOperations::read, filled)
                        }
                    }
                    post { repeat(SLOTS) { actor(CacheOperations::read, it) } }
                }
                addCustomScenario {
                    parallel {
                        thread { actor(CacheOperations::duplicate, 0) }
                        thread { actor(CacheOperations::bound) }
                    }
                    post { actor(CacheOperations::read, 0) }
                }
            }
        }
        Lincheck.runConcurrentTest(settings, CacheOperations::class)
        println("lincheck " + if (controlled) "model passed" else "stress passed")
    }
}
