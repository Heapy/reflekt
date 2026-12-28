package io.heapy.reflekt

import io.heapy.reflekt.invocation.GeneratedFunction
import io.heapy.reflekt.metadata.ClassMetadata
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import io.heapy.reflekt.selection.ConstructorResolver
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.reflect.*
import kotlin.test.*

class ConstructorPublicationTest {
    private class State(var left: Int, var right: Int) {
        constructor() : this(0, 0)
    }

    // Two constructors skip the single-candidate shortcut. Two setters make requiresView
    // probe a hashed map rather than an empty map or a singleton.
    private fun resolver(onHash: () -> Unit): ConstructorResolver {
        val armed = AtomicBoolean()
        val empty: KFunction0<State> = ::State
        val pair: KFunction2<Int, Int, State> = ::State
        val key = object : KFunction<State> by empty {
            override fun hashCode(): Int {
                if (armed.compareAndSet(true, false)) onHash()
                return System.identityHashCode(this)
            }
        }
        val table = buildMetadata {
            add(key, typeOf<() -> State>(), FUNCTION_CONSTRUCTOR, emptyList()) { State() }
            add(pair, typeOf<(Int, Int) -> State>(), FUNCTION_CONSTRUCTOR, emptyList()) {
                State(it[0] as Int, it[1] as Int)
            }
            plainParameter("left", PARAMETER_VALUE)
            plainParameter("right", PARAMETER_VALUE)
            for (field in listOf(State::left, State::right)) {
                add(field, typeOf<(State) -> Int>(), FUNCTION_FINAL, emptyList()) { field.get(it[0] as State) }
                plainParameter(null, PARAMETER_INSTANCE)
                add(field, typeOf<(State, Int) -> Unit>(), FUNCTION_SETTER, emptyList()) {
                    field.set(it[0] as State, it[1] as Int)
                }
                plainParameter(null, PARAMETER_INSTANCE)
                plainParameter("value", PARAMETER_VALUE)
            }
            complete(COMPLETE_CONSTRUCTORS)
        }
        val resolver = ConstructorResolver(table)
        armed.set(true)
        return resolver
    }

    @Test fun constructorHashMayWaitForAnotherReaderOfTheSameTable() {
        val worker = Executors.newSingleThreadExecutor { Thread(it, "constructor reader").apply { isDaemon = true } }
        try {
            lateinit var source: ConstructorResolver
            lateinit var published: Any
            source = resolver {
                val entered = CountDownLatch(1)
                val next = worker.submit<Any> {
                    entered.countDown()
                    source.all()
                }
                assertTrue(entered.await(5, SECONDS))
                published = next.get(5, SECONDS)
            }
            val outer = source.all()
            assertSame(published, outer)
            assertSame(published, source.all())
            assertEquals(2, assertIs<List<*>>(published).size)
        } finally {
            worker.shutdownNow()
            assertTrue(worker.awaitTermination(5, SECONDS))
        }
    }

    // Reentry during table traversal is independent of access checks and the presence of setters.
    private fun onTraversal(action: () -> Unit): ConstructorResolver {
        val armed = AtomicBoolean()
        val empty: KFunction0<State> = ::State
        val rows = buildMetadata {
            add(empty, typeOf<() -> State>(), FUNCTION_CONSTRUCTOR, emptyList()) { State() }
        }.functions
        val functions = object : Map<KCallable<*>, GeneratedFunction> by rows {
            override val values: Collection<GeneratedFunction> get() {
                if (armed.compareAndSet(true, false)) action()
                return rows.values
            }
        }
        val table = ClassMetadata(
            annotations = null, superclasses = null, inheritedClasses = null, supertypes = null,
            inheritedTypes = null, starProjectedType = null, typeParameters = null, nestedClasses = null,
            sealedSubclasses = null, companionObject = null, primaryConstructor = null,
            completeness = Completeness(COMPLETE_CONSTRUCTORS), annotationDefaults = null,
            annotationTypes = null, functions = functions, setters = emptyMap(),
        )
        val resolver = ConstructorResolver(table)
        armed.set(true)
        return resolver
    }

    @Test fun recursiveConstructorSelectionKeepsTheFirstPublishedPlan() {
        lateinit var source: ConstructorResolver
        lateinit var nested: Any
        source = onTraversal { nested = source.all() }
        val outer = source.all()
        assertSame(nested, outer)
        assertSame(nested, source.all())
    }

    @Test fun aThrowingTraversalCanRetryWithoutClearingAnInnerPublication() {
        val failure = IllegalStateException("constructor key")
        val fresh = onTraversal { throw failure }
        assertSame(failure, assertFails { fresh.all() })
        assertSame(fresh.all(), fresh.all())

        lateinit var source: ConstructorResolver
        lateinit var nested: Any
        source = onTraversal {
            nested = source.all()
            throw failure
        }
        assertSame(failure, assertFails { source.all() })
        assertSame(nested, source.all())
    }
}
