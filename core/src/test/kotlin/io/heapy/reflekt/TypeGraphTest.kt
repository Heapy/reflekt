package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.IndexSink
import io.heapy.reflekt.index.ReflektIndex
import io.heapy.reflekt.index.indexedEntry
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.types.*
import kotlin.reflect.*
import kotlin.test.*

private interface RootNode<T>
private interface Left0<T> : RootNode<List<T?>>
private interface Right0<T> : RootNode<List<T?>>
private interface Left1<T> : Left0<T>, Right0<T>
private interface Right1<T> : Left0<T>, Right0<T>
private interface Left2<T> : Left1<T>, Right1<T>
private interface Right2<T> : Left1<T>, Right1<T>
private interface Left3<T> : Left2<T>, Right2<T>
private interface Right3<T> : Left2<T>, Right2<T>
private interface Left4<T> : Left3<T>, Right3<T>
private interface Right4<T> : Left3<T>, Right3<T>
private interface Left5<T> : Left4<T>, Right4<T>
private interface Right5<T> : Left4<T>, Right4<T>
private class LeafNode : Left5<String>, Right5<String>
private interface ForeignNode<T> : Collection<T?>
private interface CompiledNode<T> : RootNode<T>
private interface Bridge<T> : ForeignNode<T>, CompiledNode<T>
private interface BridgeLeaf : Bridge<String>
private interface AddedParent
private interface SharedAncestor<T> : AddedParent
private interface ForeignSide<T> : SharedAncestor<T>
private interface IndexedSide<T> : SharedAncestor<T>
private interface MixedLeaf : ForeignSide<String>, IndexedSide<String>
private class InvalidA<T>
private class InvalidB<T>

// Only the generated edge to RootNode is wrapped. The substituted result is a normal KType.
private class TracedEdge(private val edge: KType, private val read: () -> Unit) : KType by edge {
    override val classifier: KClassifier? get() {
        read()
        return edge.classifier
    }
}

private var rootReads = 0
private var cycleReads = 0

/** Exercise indexedEntry and the ordinary lazy metadata path without replacing the process-wide index. */
class TypeGraphProvider : ReflektIndex {
    override fun formatVersion() = IndexFormat.VERSION
    override fun register(sink: IndexSink) {
        fun type(owner: KClass<*>, edges: MetadataBuilder.(KType) -> List<KType>) {
            sink.addType(owner, "", "", null, 0, null) { builder ->
                builder.declare(owner, "T", KVariance.INVARIANT)
                builder.supertypes(builder.edges(builder.parameterType(0, false)))
            }
        }
        fun MetadataBuilder.edge(owner: KClass<*>, argument: KType) =
            classType(owner, false, false, KTypeProjection.invariant(argument))

        type(RootNode::class) { listOf(typeOf<Any>()) }
        for (owner in listOf(Left0::class, Right0::class)) {
            type(owner) {
                val root = edge(RootNode::class, edge(List::class, parameterType(0, true)))
                listOf(TracedEdge(root) { rootReads++ })
            }
        }
        val levels = listOf(
            listOf(Left0::class, Right0::class), listOf(Left1::class, Right1::class),
            listOf(Left2::class, Right2::class), listOf(Left3::class, Right3::class),
            listOf(Left4::class, Right4::class), listOf(Left5::class, Right5::class),
        )
        for ((parents, children) in levels.zipWithNext()) {
            for (child in children) type(child) { t -> parents.map { edge(it, t) } }
        }
        sink.addType(LeafNode::class, "", "", null, 0, null) {
            it.typeParameters(emptyList())
            it.supertypes(listOf(typeOf<Left5<String>>(), typeOf<Right5<String>>()))
        }

        // Only the foreign branch may use Bridge's compiled closure. Its sibling has a newer provider.
        type(Bridge::class) { t ->
            val foreign = edge(ForeignNode::class, t)
            val nullable = parameterType(0, true)
            allSupertypes(listOf(foreign, edge(Collection::class, nullable), edge(Iterable::class, nullable),
                typeOf<Any>(), edge(CompiledNode::class, t), typeOf<RootNode<Int>>()))
            listOf(foreign, edge(CompiledNode::class, t))
        }
        sink.addType(CompiledNode::class, "", "", null, 0, null) {
            it.declare(CompiledNode::class, "T", KVariance.INVARIANT)
            it.allSupertypes(listOf(it.edge(RootNode::class, it.parameterType(0, false)), typeOf<Any>()))
        }
        sink.addType(BridgeLeaf::class, "", "", null, 0, null) {
            it.typeParameters(emptyList())
            it.supertypes(listOf(typeOf<Bridge<String>>()))
        }

        sink.addType(AddedParent::class, "", "", null, 0, null) { it.plainClass(AddedParent::class) }
        type(SharedAncestor::class) { listOf(typeOf<AddedParent>()) }
        type(IndexedSide::class) { t -> listOf(edge(SharedAncestor::class, t)) }
        sink.addType(MixedLeaf::class, "", "", null, 0, null) {
            it.typeParameters(emptyList())
            it.supertypes(listOf(typeOf<ForeignSide<String>>(), typeOf<IndexedSide<String>>()))
            it.allSupertypes(listOf(typeOf<ForeignSide<String>>(), typeOf<SharedAncestor<String>>(),
                typeOf<Any>(), typeOf<IndexedSide<String>>()))
        }

        // An invalid provider can loop while changing every projection. Stop a regression before stack overflow.
        for ((from, to) in listOf(InvalidA::class to InvalidB::class, InvalidB::class to InvalidA::class)) {
            type(from) { t ->
                listOf(TracedEdge(edge(to, edge(List::class, t))) { check(++cycleReads < 16) })
            }
        }
    }
}

class TypeGraphTest {
    @Test fun equivalentInvariantLayersDoNotRevisitEveryPathToTheSameArgument() {
        val builder = MetadataBuilder()
        fun list(type: KType, mutable: Boolean) = builder.classType(
            List::class, false, mutable, KTypeProjection.invariant(type),
        )
        var reads = 0
        val top = object : KType by typeOf<Any?>() {
            override val classifier: KClassifier get() {
                reads++
                return Any::class
            }
        }
        var left = typeOf<List<*>>()
        var right = list(top, mutable = false)
        val depth = 11
        repeat(depth) {
            left = list(left, mutable = true)
            right = list(right, mutable = true)
        }
        assertEquals(true, resolveSubtype(left, right))
        assertEquals(1, reads, "Expected a single leaf check at depth $depth")
        reads = 0
        assertEquals(true, resolveSubtype(right, left))
        assertEquals(1, reads, "Expected a single leaf check at depth $depth")
    }

    @Test fun aSharedGenericAncestorIsExpandedOncePerDeclaration() {
        val metadata = assertNotNull(indexedEntry(LeafNode::class)).details
        rootReads = 0
        val parents = assertNotNull(metadata.allSupertypes)
        assertEquals(14, parents.size)
        assertEquals(typeOf<RootNode<List<String?>>>(), parents.single { it.classifier == RootNode::class })
        assertTrue(rootReads <= 4, "Repeated generic diamond edge reads: $rootReads")
        assertFails { (parents as MutableList<*>).clear() }
        assertEquals(parents.map { it.classifier as KClass<*> }, metadata.allSuperclasses)
        assertEquals(true, resolveSubtype(typeOf<LeafNode>(), typeOf<RootNode<List<String?>>>()))
        assertEquals(false, resolveSubtype(typeOf<LeafNode>(), typeOf<RootNode<List<String>>>()))
    }

    @Test fun aCycleWithGrowingArgumentsHasNoUsableClosure() {
        cycleReads = 0
        assertNull(assertNotNull(indexedEntry(InvalidA::class)).details.allSupertypes)
        assertTrue(cycleReads < 16)
    }

    @Test fun aReplacedDeclarationCannotSilentlyDiscardAnOldTypeArgument() {
        val stale = object : KType by typeOf<CompiledNode<String>>() {
            override val arguments = listOf(KTypeProjection.invariant(typeOf<String>()), KTypeProjection.STAR)
        }
        assertNull(resolveSubtype(stale, typeOf<CompiledNode<String>>()))
        assertNull(resolveSubtype(stale, typeOf<RootNode<String>>()))
    }

    @Test fun aNewGenericParentCannotExposeUnboundParametersThroughAnOldEdge() {
        val old = object : KType by typeOf<CompiledNode<String>>() {
            override val arguments = emptyList<KTypeProjection>()
        }
        val metadata = buildMetadata { supertypes(listOf(old)) }
        assertNull(metadata.allSupertypes)
    }

    @Test fun aForeignBranchCannotRestoreStaleArgumentsFromAnIndexedSibling() {
        val metadata = assertNotNull(indexedEntry(BridgeLeaf::class)).details
        val parents = assertNotNull(metadata.allSupertypes)
        assertEquals(listOf(typeOf<Bridge<String>>(), typeOf<ForeignNode<String>>(), typeOf<Collection<String?>>(),
            typeOf<Iterable<String?>>(), typeOf<Any>(), typeOf<CompiledNode<String>>(), typeOf<RootNode<String>>()), parents)
        assertEquals(true, resolveSubtype(typeOf<BridgeLeaf>(), typeOf<RootNode<String>>()))
        assertEquals(false, resolveSubtype(typeOf<BridgeLeaf>(), typeOf<RootNode<Int>>()))
    }

    @Test fun seeingACompiledAncestorDoesNotHideItsInstalledParentsOnAnotherBranch() {
        val metadata = assertNotNull(indexedEntry(MixedLeaf::class)).details
        val parents = assertNotNull(metadata.allSupertypes)
        assertEquals(1, parents.count { it.classifier == SharedAncestor::class })
        assertTrue(typeOf<AddedParent>() in parents)
    }
}
