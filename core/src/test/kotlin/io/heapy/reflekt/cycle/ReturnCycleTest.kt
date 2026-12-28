package io.heapy.reflekt.cycle

import io.heapy.reflekt.ScopeClasses
import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.model.*
import kotlin.jvm.internal.Reflection
import kotlin.reflect.*
import kotlin.test.*

private interface Label<T>
private interface Unindexed : Label<String>
private interface Wide<R> { fun rows(): R }
private interface ToLeft { fun rows(): List<Left> }
private interface ToRight { fun rows(): List<Right> }
private abstract class Left : Wide<List<Label<String>>>, ToRight, Unindexed
private abstract class Right : Wide<List<Label<String>>>, ToLeft, Label<String>

/** Selecting the narrower rows() return type needs the other class's generic Label edge. */
class ReturnCycleIndex : ReflektIndex {
    override fun formatVersion() = IndexFormat.VERSION

    override fun register(sink: IndexSink) {
        sink.addType(Label::class, "", "", null, 0, null) {
            it.declare(Label::class, "T", KVariance.INVARIANT)
            it.supertypes(listOf(typeOf<Any>()))
            it.complete(COMPLETE_FUNCTIONS)
        }
        sink.addType(Wide::class, "", "", null, 0, null) {
            it.declare(Wide::class, "R", KVariance.INVARIANT)
            it.rows(Wide<*>::rows, typeOf<Wide<*>>(), it.parameterType(0, false))
        }
        sink.addType(ToLeft::class, "", "", null, 0, null) {
            it.typeParameters(emptyList())
            it.rows(ToLeft::rows, typeOf<ToLeft>(), typeOf<List<Left>>())
        }
        sink.addType(ToRight::class, "", "", null, 0, null) {
            it.typeParameters(emptyList())
            it.rows(ToRight::rows, typeOf<ToRight>(), typeOf<List<Right>>())
        }
        sink.node(Left::class, typeOf<ToRight>())
        sink.node(Right::class, typeOf<ToLeft>())
    }

    private fun MetadataBuilder.rows(reference: KFunction<*>, owner: KType, result: KType) {
        supertypes(listOf(typeOf<Any>()))
        addPlain(reference, FUNCTION_DECLARED or FUNCTION_ABSTRACT, result, owner, null) { error("unused") }
        plainParameter(null, PARAMETER_INSTANCE)
        complete(COMPLETE_FUNCTIONS)
    }

    private fun IndexSink.node(owner: KClass<*>, side: KType) {
        var entered = false
        val flags = if (owner == Left::class) CLASS_LINK_MEMBERS else 0
        addType(owner, "", "", null, flags, null) { table ->
            check(!entered) { "Recursive member initialization of $owner" }
            entered = true
            table.typeParameters(emptyList())
            val wide = typeOf<Wide<List<Label<String>>>>()
            val label = typeOf<Label<String>>()
            if (owner == Left::class) {
                // A missing intermediate must still contribute its compiled generic edge.
                table.allSupertypes(listOf(listOf(wide), listOf(side), listOf(typeOf<Unindexed>(), label)))
            } else {
                table.supertypes(listOf(wide, side, label))
                table.complete(COMPLETE_DECLARED_FUNCTIONS)
            }
        }
    }
}

// Repeating this test in one JVM must relink both tables, including after a prior successful run.
private class ReturnCycleLoader : ScopeClasses(
    ReflektIndex::class.java.classLoader, ReturnCycleIndex::class.java.name,
    Left::class.java.name, Right::class.java.name, Label::class.java.name, Unindexed::class.java.name,
    Wide::class.java.name, ToLeft::class.java.name, ToRight::class.java.name,
) {
    override fun getResources(name: String) = if (name == "META-INF/services/${ReflektIndex::class.java.name}")
        parent.getResources("cycles/$name") else super.getResources(name)
}

class ReturnCycleTest {
    @Test fun crossReferencedReturnTypesUseActiveFactsWithoutPublishingPartialMemberTables() {
        val loader = ReturnCycleLoader()
        val left = loader.loadClass(Left::class.java.name).kotlin
        val right = loader.loadClass(Right::class.java.name).kotlin
        for ((key, other) in listOf(left to right, right to left)) {
            val expected = Reflection.typeOf(List::class.java, KTypeProjection.invariant(Reflection.typeOf(other.java)))
            val entry = assertNotNull(indexedEntry(key))
            val snapshot = entry.details
            val row = snapshot.functions.values.single()
            assertEquals(expected, row.returnType)
            assertEquals(key, row.signature.arguments.first().type?.classifier)
            assertSame(snapshot, entry.details)
        }
    }
}
