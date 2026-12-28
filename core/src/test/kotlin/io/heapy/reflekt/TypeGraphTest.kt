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
private interface BrokenBridge<T> : ForeignNode<T>
private interface CompiledNode<T> : RootNode<T>
private interface Bridge<T> : ForeignNode<T>, CompiledNode<T>
private interface BridgeLeaf : Bridge<String>
private interface PublishedRows : MutableList<Int>
private interface PublishedValues : MutableCollection<Int>
private interface AddedParent
private interface SharedAncestor<T> : AddedParent
private interface ForeignSide<T> : SharedAncestor<T>
private interface IndexedSide<T> : SharedAncestor<T>
private interface MixedLeaf : ForeignSide<String>, IndexedSide<String>
private interface Bounded<out T : Number>
private interface LostInfo<T> : RootNode<T>
private interface LostEdges<T> : RootNode<T>
private interface NoAncestor<T> : RootNode<T>
private interface NoProjection<T> : RootNode<T>
private interface UnboundDirect<T> : RootNode<T>
private interface UnboundCompiled<T> : RootNode<T>
private interface Growing<T> : RootNode<T>
private interface Evolved<T> : RootNode<T>
private interface ThirdParty : RootNode<String>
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
        sink.addType(Bridge::class, "", "", null, 0, null) { builder ->
            with(builder) {
                declare(Bridge::class, "T", KVariance.INVARIANT)
                val argument = parameterType(0, false)
                val foreign = edge(ForeignNode::class, argument)
                val nullable = parameterType(0, true)
                allSupertypes(listOf(
                    listOf(foreign, edge(Collection::class, nullable), edge(Iterable::class, nullable), typeOf<Any>()),
                    listOf(edge(CompiledNode::class, argument), typeOf<RootNode<Int>>(), typeOf<Any>()),
                ))
            }
        }
        sink.addType(CompiledNode::class, "", "", null, 0, null) {
            it.declare(CompiledNode::class, "T", KVariance.INVARIANT)
            it.allSupertypes(listOf(listOf(it.edge(RootNode::class, it.parameterType(0, false)), typeOf<Any>())))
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
            val shared = listOf(typeOf<SharedAncestor<String>>(), typeOf<Any>())
            it.allSupertypes(listOf(listOf(typeOf<ForeignSide<String>>()) + shared,
                listOf(typeOf<IndexedSide<String>>()) + shared))
        }

        sink.addType(Bounded::class, "", "", null, 0, null) { builder ->
            builder.declare(Bounded::class, "N", KVariance.OUT)
            builder.bounds(0, typeOf<Number>())
        }
        sink.addType(LostInfo::class, "", "", null, 0, null) {}
        sink.addType(LostEdges::class, "", "", null, 0, null) { it.declare(LostEdges::class, "T", KVariance.INVARIANT) }
        sink.addType(NoAncestor::class, "", "", null, 0, null) {
            it.declare(NoAncestor::class, "T", KVariance.INVARIANT)
            it.allSupertypes(listOf(listOf(typeOf<Any>())))
        }
        // A frozen class may lack the type parameter of a newer declaration or refer to a removed one.
        val unknown = MetadataBuilder().apply { declare(NoProjection::class, "Removed", KVariance.INVARIANT) }
        val invalid = unknown.edge(RootNode::class, unknown.parameterType(0, false))
        sink.addType(BrokenBridge::class, "", "", null, 0, null) {
            it.declare(BrokenBridge::class, "T", KVariance.INVARIANT)
            val direct = it.edge(ForeignNode::class, it.parameterType(0, false))
            val stale = it.edge(Collection::class, unknown.parameterType(0, true))
            it.allSupertypes(listOf(listOf(direct, stale, typeOf<Any>())))
        }
        sink.addType(NoProjection::class, "", "", null, 0, null) {
            it.declare(NoProjection::class, "T", KVariance.INVARIANT)
            it.allSupertypes(listOf(listOf(invalid)))
        }
        type(UnboundDirect::class) { listOf(invalid) }
        sink.addType(UnboundCompiled::class, "", "", null, 0, null) {
            it.declare(UnboundCompiled::class, "T", KVariance.INVARIANT)
            it.allSupertypes(listOf(listOf(invalid)))
        }
        sink.addType(Growing::class, "", "", null, 0, null) {
            it.declare(Growing::class, "T", KVariance.INVARIANT)
            it.declare(Growing::class, "U", KVariance.INVARIANT)
        }
        sink.addType(Evolved::class, "", "", null, 0, null) {
            it.declare(Evolved::class, "T", KVariance.INVARIANT)
            it.allSupertypes(listOf(listOf(invalid), listOf(typeOf<RootNode<String>>(), typeOf<Any>())))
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

    @Test fun onlyStarsCanSkipAMissingGenericParentIndex() {
        fun assertRelation(expected: Boolean?, child: KType, parent: KType) = assertEquals(expected, resolveSubtype(child, parent))
        assertRelation(null, typeOf<ThirdParty>(), typeOf<RootNode<String>>())
        assertRelation(true, typeOf<ThirdParty>(), typeOf<RootNode<*>>())
        assertRelation(false, typeOf<ThirdParty>(), typeOf<List<*>>())
        assertRelation(true, typeOf<CompiledNode<Int>>(), typeOf<RootNode<*>>())
        val direct = listOf(typeOf<Any>(), typeOf<AddedParent>())
        assertEquals(direct, buildMetadata { supertypes(direct) }.allSupertypes)
        assertEquals(listOf(typeOf<Any>()), buildMetadata { supertypes(listOf(typeOf<Any>(), typeOf<Any>())) }.allSupertypes)
        val fresh = buildMetadata { supertypes(emptyList()); allSuperclasses(listOf(List::class)) }
        assertEquals(emptyList(), fresh.allSuperclasses)
        val newer = buildMetadata {
            superclasses(listOf(CompiledNode::class))
            supertypes(listOf(typeOf<CompiledNode<Int>>()))
            allSuperclasses(listOf(CompiledNode::class, Any::class))
        }
        assertEquals(listOf(CompiledNode::class, RootNode::class, Any::class), newer.allSuperclasses)
    }

    @Test fun upperBoundsControlCapturedStarsAndIndexedArityOverridesAStaleDeclaration() {
        assertEquals(true, resolveSubtype(typeOf<Bounded<*>>(), typeOf<Bounded<Number>>()))
        assertEquals(false, resolveSubtype(typeOf<Bounded<*>>(), typeOf<Bounded<Int>>()))
        assertEquals(true, resolveSubtype(typeOf<Bounded<Int>>(), typeOf<Bounded<Number>>()))
        val old = typeOf<Growing<String>>().arguments
        assertFailsWith<IllegalArgumentException> { projectType(Growing::class, old, false) }
        assertEquals(old + old, projectType(Growing::class, old + old, false).arguments)
        assertEquals(typeOf<LostInfo<Int>>(), projectType(LostInfo::class, typeOf<LostInfo<Int>>().arguments, false))
    }

    @Test fun incompleteOrUnsubstitutableParentDoesNotBecomeAFalseAnswer() {
        for (source in listOf(typeOf<LostInfo<Int>>(), typeOf<LostEdges<Int>>(), typeOf<NoAncestor<Int>>(),
            typeOf<NoProjection<Int>>(), typeOf<UnboundDirect<Int>>(), typeOf<UnboundCompiled<Int>>())) {
            assertNull(resolveSubtype(source, typeOf<RootNode<Int>>()), source.toString())
        }
        assertEquals(true, resolveSubtype(typeOf<Evolved<String>>(), typeOf<RootNode<String>>()))
        assertNull(resolveSubtype(typeOf<Evolved<String>>(), typeOf<RootNode<Int>>()))
        for (edge in listOf(typeOf<LostEdges<Int>>(), typeOf<UnboundDirect<Int>>(), typeOf<UnboundCompiled<Int>>())) {
            assertNull(buildMetadata { supertypes(listOf(edge)) }.allSupertypes, edge.toString())
        }
        assertEquals(listOf(typeOf<CompiledNode<Int>>(), typeOf<RootNode<Int>>(), typeOf<Any>()),
            linkedSupertypes(listOf(listOf(typeOf<CompiledNode<Int>>()))))
        assertEquals(listOf(typeOf<AddedParent>(), typeOf<Any>()),
            linkedSupertypes(listOf(listOf(typeOf<AddedParent>()))))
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

    @Test fun separateClosuresPreserveOrderAndDistinctKotlinViewsOfTheSameJavaClass() {
        val root = typeOf<Any>()
        val left = listOf(typeOf<PublishedRows>(), typeOf<MutableList<Int>>(), typeOf<Collection<Int>>(),
            typeOf<Iterable<Int>>(), root)
        val right = listOf(typeOf<PublishedValues>(), typeOf<MutableCollection<Int>>(), typeOf<Iterable<Int>>(), root)
        for ((first, second) in listOf(left to right, right to left)) {
            val branches = listOf(first, second, listOf(root))
            val expected = (first + second).distinct()
            assertEquals(expected, linkedSupertypes(branches))
            assertEquals(expected.map { it.classifier }, linkedSuperclasses(branches))
        }
    }

    @Test fun replacingTheFirstParentDoesNotDiscardOrLeakSharedTypes() {
        val root = typeOf<Any>()
        val replaced = typeOf<AddedParent>()
        val old = listOf(replaced, typeOf<MutableList<Int>>(), typeOf<Collection<Int>>(), typeOf<Iterable<Int>>(), root)
        val other = listOf(typeOf<PublishedValues>(), typeOf<MutableCollection<Int>>(), typeOf<Iterable<Int>>(), root)
        assertEquals((listOf(replaced, root) + other).distinct(), linkedSupertypes(listOf(old, other, listOf(root))))
    }

    @Test fun aRemovedIndirectParentDoesNotDiscardLaterUnindexedEdges() {
        val root = typeOf<Any>()
        val rows = typeOf<PublishedRows>()
        val parents = listOf(typeOf<MutableList<Int>>(), typeOf<Collection<Int>>(), typeOf<Iterable<Int>>(), root)
        val path = listOf(rows, typeOf<AddedParent>()) + parents
        assertEquals(listOf(rows) + parents, linkedSupertypes(listOf(path, listOf(root))))
    }

    @Test fun theBuilderFreezesTheBranchTableAndItsRows() {
        val root = typeOf<Any>()
        val rows = typeOf<PublishedRows>()
        val path = mutableListOf(rows, typeOf<MutableList<Int>>(), typeOf<Collection<Int>>(), typeOf<Iterable<Int>>(), root)
        val expected = path.toList()
        val branches = mutableListOf(path, mutableListOf(root))
        val data = buildMetadata { allSupertypes(branches) }
        path.clear()
        branches.clear()
        assertEquals(listOf(rows, root), data.supertypes)
        assertEquals(expected, data.allSupertypes)
        assertFails { (data.inheritedTypes as MutableList<*>).clear() }
        assertFails { (data.inheritedTypes!!.first() as MutableList<*>).clear() }
    }

    @Test fun aDirectReplacementDoesNotReuseAnOlderFallback() {
        val root = typeOf<Any>()
        val rows = typeOf<PublishedRows>()
        val direct = mutableListOf(rows)
        val data = buildMetadata {
            allSupertypes(listOf(listOf(rows, typeOf<MutableList<Int>>(), root)))
            supertypes(direct)
        }
        direct.clear()
        assertEquals(listOf(rows), data.supertypes)
        assertNull(data.allSupertypes)
    }

    @Test fun anUnboundIndirectProjectionOnAForeignBranchInvalidatesTheEntireClosure() {
        val frozen = listOf(typeOf<BrokenBridge<String>>(), typeOf<ForeignNode<String>>(),
            typeOf<Collection<String?>>(), typeOf<Iterable<String?>>(), typeOf<Any>())
        val owners = frozen.map { it.classifier as KClass<*> }
        val metadata = buildMetadata {
            allSuperclasses(owners)
            supertypes(listOf(frozen.first()))
        }
        assertNull(metadata.allSupertypes)
        assertEquals(owners, metadata.allSuperclasses)
        assertEquals(frozen, linkedSupertypes(listOf(frozen)))
    }

    @Test fun anEmptyBranchCannotHideLaterBranchesOfALiteral() {
        val frozen = listOf(typeOf<PublishedValues>(), typeOf<MutableCollection<Int>>(),
            typeOf<Iterable<Int>>(), typeOf<Any>())
        assertEquals(frozen, linkedSupertypes(listOf(emptyList(), frozen)))
    }

    @Test fun aMalformedReplacementKeepsTheOriginalLiteralClosureInOrder() {
        cycleReads = 0
        val root = typeOf<Any>()
        val broken = typeOf<InvalidA<String>>()
        val branches = listOf(listOf(broken, root), listOf(typeOf<PublishedValues>(), typeOf<MutableCollection<Int>>(), root))
        assertEquals(branches.flatten().distinct(), linkedSupertypes(branches))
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

    @Test fun anIndexedRootDoesNotRequireATransitiveTableAndNewSlotsBlockExpansion() {
        val simple = buildMetadata { superclasses(listOf(Any::class)) }
        assertEquals(listOf(Any::class), simple.allSuperclasses)
        val old = typeOf<Growing<String>>()
        assertNull(buildMetadata { allSupertypes(listOf(listOf(old))) }.allSupertypes)
        val incomplete = listOf(typeOf<Growing<String>>(), typeOf<Any>())
        assertEquals(incomplete, linkedSupertypes(listOf(incomplete)))
    }
}
