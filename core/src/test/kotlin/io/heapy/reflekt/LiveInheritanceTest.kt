package io.heapy.reflekt

import io.heapy.reflekt.index.activeHeader
import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.*
import io.heapy.reflekt.model.*
import kotlin.jvm.internal.*
import kotlin.reflect.*
import kotlin.test.*

private open class LiveParent<T>(var value: T) {
    val label: String get() = "value=$value"
    open fun echo(item: T): T = item
    fun <U : T> select(other: U): U = other
    fun <U : T> copy(other: T, fallback: U): T = other ?: fallback
    @Suppress("REDUNDANT_PROJECTION")
    fun views(items: List<out T>): Map<out T, out List<out T>> = mapOf(value to items)
    fun pair(a: Int, b: Int) = a + b
    fun own() = "own"
}

private interface LiveMarker
@Suppress("REDUNDANT_PROJECTION")
private class LiveList : LiveParent<List<out String>>(emptyList())
private class LiveLeaf : LiveParent<String>("initial"), LiveMarker, java.io.Serializable {
    var past = 0
    fun gone() = "removed"
}

private annotation class LiveLabel(val text: String)

class LiveInheritanceTest {
    @Test fun anIncompleteParentCannotProveAnOverrideThroughAnUnboundType() {
        val unknown = MetadataBuilder().apply { declare(LiveLabel::class, "Other", KVariance.OUT) }
            .parameterType(0, false)
        val installed = parent(0) { owner, _ ->
            addPlain(LiveParent<String>::echo, FUNCTION_DECLARED, unknown, owner, unknown) { error("unlinked") }
            receiver()
            plainParameter("item", PARAMETER_VALUE)
        }
        val key = FunctionReferenceImpl(2, LiveLeaf::class.java, "echo", "echo(Ljava/lang/String;)Ljava/lang/String;", 0)
        val result = child(installed) {
            addPlain(key, 0, typeOf<String>(), typeOf<LiveLeaf>(), typeOf<String>()) { it[1] }
            inheritedFrom(0)
            receiver()
            plainParameter("item", PARAMETER_VALUE)
        }
        assertFalse(result.knowsFunctions)
        assertSame(key, result.functions.values.single().reference)
        assertEquals("compiled", result.functions.getValue(key).call(LiveLeaf(), "compiled"))
    }

    private val members = COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES
    private val declared = COMPLETE_DECLARED_FUNCTIONS or COMPLETE_DECLARED_PROPERTIES

    private fun MetadataBuilder.receiver() = plainParameter(null, PARAMETER_INSTANCE)
    private fun MetadataBuilder.signature(vararg types: KType): KType {
        val owner = when (types.size) {
            2 -> Function1::class
            3 -> Function2::class
            4 -> Function3::class
            else -> error("unsupported arity")
        }
        return classType(owner, false, false, *types.map(KTypeProjection::invariant).toTypedArray())
    }

    private fun parent(mask: Int = members, populate: MetadataBuilder.(KType, KType) -> Unit = { _, _ -> }) =
        buildMetadata {
            declare(LiveParent::class, "T", KVariance.INVARIANT)
            bounds(0, typeOf<Any?>())
            val slot = parameterType(0, false)
            val owner = classType(LiveParent::class, false, false, KTypeProjection.invariant(slot))
            populate(owner, slot)
            complete(mask)
        }

    private fun child(
        parent: ClassMetadata?, flags: Int = CLASS_LINK_MEMBERS,
        edges: List<KType> = listOf(typeOf<LiveParent<String>>()), configure: MetadataBuilder.() -> Unit = {},
    ): ClassMetadata {
        val builder = MetadataBuilder()
        builder.supertypes(edges)
        builder.complete(declared)
        builder.configure()
        return builder.buildFor(LiveLeaf::class, linkingClass(flags)) { if (it == LiveParent::class) parent else null }
    }

    private fun MetadataBuilder.stale() {
        addPlain(LiveLeaf::gone, 0, typeOf<String>(), typeOf<LiveLeaf>(), null) { "old" }
        receiver()
        annotationType(LiveLabel::class, "obsolete")
        addPlain(LiveLeaf::past, 0, typeOf<Int>(), typeOf<LiveLeaf>(), null) { -1 }
        receiver()
        annotationType(LiveLabel::class, "obsolete")
        addPlain(LiveLeaf::past, FUNCTION_SETTER, typeOf<Unit>(), typeOf<LiveLeaf>(), typeOf<Int>()) { error("old") }
        receiver()
        plainParameter("value", PARAMETER_VALUE)
    }

    @Test fun plainClassesPublishAnyWithoutRequestingParentLinking() {
        for (flags in listOf(0, CLASS_LINK_MEMBERS)) {
            val builder = MetadataBuilder().apply {
                complete(declared)
                supertypes(listOf(typeOf<LiveParent<String>>()))
                plainClass(LiveLeaf::class)
                assertFailsWith<NoSuchElementException> { allSupertypes(listOf(emptyList())) }
            }
            assertNull(builder.parentEdges(ClassModifiers(flags)))
            val table = builder.publishFor(LiveLeaf::class)
            assertEquals(listOf(typeOf<Any>()), table.supertypes)
            assertNull(table.inheritedTypes)
            assertEquals(0, table.completeness and UNINDEXED_PARENT)
        }
    }

    @Test fun bothExplicitParentFormatsRestoreLinkingAfterPlainClass() {
        for (branches in listOf(false, true)) {
            val edge = typeOf<LiveParent<String>>()
            val builder = MetadataBuilder().apply {
                complete(declared)
                plainClass(LiveLeaf::class)
                if (branches) allSupertypes(listOf(listOf(edge))) else supertypes(listOf(edge))
                assertFailsWith<NoSuchElementException> { allSupertypes(listOf(emptyList())) }
            }
            val lookups = mutableListOf<KClass<*>>()
            val table = builder.buildFor(LiveLeaf::class, linkingClass(0)) {
                lookups.add(it)
                parent()
            }
            assertEquals(listOf<KClass<*>>(LiveParent::class), lookups)
            assertEquals(listOf(edge), table.supertypes)
            assertTrue(table.knowsMembers)
        }
    }

    @Test fun aFrozenChildCannotCertifyAGroupThatAnInstalledParentNoLongerCovers() {
        for (missing in listOf(COMPLETE_FUNCTIONS, COMPLETE_PROPERTIES, members)) {
            val builder = MetadataBuilder().apply {
                complete(members)
                supertypes(listOf(typeOf<LiveParent<String>>()))
            }
            val installed = parent(members and missing.inv())
            val table = builder.buildFor(LiveLeaf::class, linkingClass(CLASS_LINK_MEMBERS)) { installed }
            assertFalse(table.stableMembers)
            assertFalse(table.covers(ClassOperation.MEMBERS, false))
            assertTrue(table.covers(ClassOperation.DECLARED_MEMBERS, false))
            assertEquals(missing and COMPLETE_FUNCTIONS == 0, table.covers(ClassOperation.MEMBER_FUNCTIONS, false))
            assertEquals(missing and COMPLETE_PROPERTIES == 0, table.covers(ClassOperation.MEMBER_PROPERTIES, false))
        }
    }

    @Test fun linkingHeadersAreIsolatedAndRestoredAfterALookupFailure() {
        val owner = linkingClass(CLASS_LINK_MEMBERS)
        fun builder() = MetadataBuilder().apply {
            typeParameters(emptyList())
            supertypes(listOf(typeOf<LiveParent<String>>()))
            stale()
        }
        lateinit var previous: ClassMetadata
        val error = IllegalStateException("dependency")
        assertSame(error, assertFailsWith<IllegalStateException> {
            builder().buildFor(LiveLeaf::class, owner) {
                val header = assertNotNull(owner.activeHeader())
                previous = header
                assertSame(header, owner.activeHeader())
                assertEquals(listOf(typeOf<LiveParent<String>>()), header.supertypes)
                assertTrue(header.functions.isEmpty() && header.setters.isEmpty())
                val foreign = java.util.concurrent.FutureTask { owner.activeHeader() }
                kotlin.concurrent.thread(isDaemon = true) { foreign.run() }
                assertNull(foreign.get(5, java.util.concurrent.TimeUnit.SECONDS))
                builder().buildFor(LiveLeaf::class, owner) {
                    assertNotSame(header, assertNotNull(owner.activeHeader()))
                    parent()
                }
                assertSame(header, owner.activeHeader())
                throw error
            }
        })
        assertNull(owner.activeHeader())
        val result = builder().buildFor(LiveLeaf::class, owner) {
            assertNotSame(previous, assertNotNull(owner.activeHeader()))
            parent()
        }
        assertNull(owner.activeHeader())
        assertNotSame(previous, result)
    }

    @Test fun aParentWithDifferentArityCannotRenewAFrozenMembersClaim() {
        val replacement = buildMetadata {
            typeParameters(emptyList())
            complete(members)
        }
        val table = child(replacement) {
            complete(members or COMPLETE_CONSTRUCTORS or (members shl INHERITABLE_SHIFT))
            stale()
        }
        assertFalse(table.stableMembers)
        assertFalse(table.covers(ClassOperation.MEMBERS, false))
        assertTrue(table.covers(ClassOperation.DECLARED_MEMBERS, false))
        assertTrue(table.knowsConstructors)
        assertEquals(0, table.completeness and (members shl INHERITABLE_SHIFT))
        assertTrue(LiveLeaf::gone in table.functions)
        assertTrue(LiveLeaf::past in table.setters)
    }

    @Test fun pruningRemovesOnlyTheCategoriesWhoseParentsAreComplete() {
        val combinations = listOf(0, COMPLETE_FUNCTIONS, COMPLETE_PROPERTIES, members)
        for (mask in combinations) {
            val result = child(parent(mask)) {
                stale()
                addPlain(LiveLeaf::own, FUNCTION_DECLARED, typeOf<String>(), typeOf<LiveLeaf>(), null) { "current" }
                receiver()
                addPlain(::LiveLeaf, FUNCTION_CONSTRUCTOR, typeOf<LiveLeaf>(), null, null) { LiveLeaf() }
                addPlain(LiveLeaf::pair, FUNCTION_STATIC, typeOf<Int>(), typeOf<Int>(), typeOf<Int>()) { 3 }
            }
            val functions = mask and COMPLETE_FUNCTIONS == 0
            val properties = mask and COMPLETE_PROPERTIES == 0
            assertEquals(!functions, result.knowsFunctions)
            assertEquals(!properties, result.knowsProperties)
            assertEquals(functions, LiveLeaf::gone in result.functions)
            assertEquals(functions, LiveLeaf::gone in result.annotationTypes!!)
            assertEquals(properties, LiveLeaf::past in result.functions)
            assertEquals(properties, LiveLeaf::past in result.setters)
            assertEquals(properties, LiveLeaf::past in result.annotationTypes)
            assertTrue(result.functions.keys.containsAll(listOf(LiveLeaf::own, ::LiveLeaf, LiveLeaf::pair)))
            assertEquals("current", result.functions.getValue(LiveLeaf::own).call(LiveLeaf()))
        }
    }

    @Test fun onlyPrivateHolesAllowRefreshAndCannotCrossAnUnresolvedParent() {
        val privateOnly = members shl INHERITABLE_SHIFT
        val owner = parent(privateOnly)
        assertFalse(owner.knowsMembers)
        val current = child(owner) { stale() }
        assertTrue(current.stableMembers)
        assertFalse(LiveLeaf::gone in current.functions)
        assertFalse(LiveLeaf::past in current.functions)
        val noEdges = MetadataBuilder().apply { complete(privateOnly) }
            .buildFor(LiveLeaf::class, linkingClass(CLASS_LINK_MEMBERS)) { error("No parent edge") }
        assertEquals(0, noEdges.completeness and privateOnly)
    }

    @Test fun missingParentEdgesCannotCertifyACompleteLiveTable() {
        val builder = MetadataBuilder()
        builder.complete(members or declared or COMPLETE_CONSTRUCTORS)
        val table = builder.buildFor(LiveLeaf::class, linkingClass(CLASS_LINK_MEMBERS)) { error("unknown parent") }
        val mask = table.completeness
        assertEquals(0, mask and members)
        assertEquals(declared, mask and declared)
        assertTrue(mask and UNINDEXED_PARENT != 0)
        assertTrue(mask and COMPLETE_CONSTRUCTORS != 0)
    }

    @Test fun linksAreConservativeWhenTheAncestryIsIncompleteOrUnexpected() {
        val installed = parent()
        for (bad in listOf(typeOf<LiveLeaf>(), typeOf<String>(), typeOf<Any>(), typeOf<LiveMarker>())) {
            val result = child(installed, edges = listOf(bad)) { stale() }
            assertFalse(result.knowsMembers)
            assertTrue(LiveLeaf::gone in result.functions)
        }
        val parentEdge = typeOf<LiveParent<String>>()
        assertFalse(child(null).knowsMembers)
        val both = listOf(parentEdge, typeOf<LiveMarker>())
        val missing = child(installed, edges = both)
        assertFalse(missing.knowsMembers)
        assertTrue(missing.completeness and UNINDEXED_PARENT != 0)
        val skipped = child(installed, CLASS_MARKER_INTERFACES, both)
        assertTrue(skipped.knowsMembers)
        assertTrue(skipped.completeness and UNINDEXED_PARENT != 0)
        val bootstrap = child(installed, CLASS_MARKER_INTERFACES, listOf(typeOf<java.io.Serializable>(), parentEdge))
        assertTrue(bootstrap.knowsMembers)
        assertEquals(0, bootstrap.completeness and UNINDEXED_PARENT)
        val transitive = child(parent(members or UNINDEXED_PARENT))
        assertTrue(transitive.completeness and UNINDEXED_PARENT != 0)
        val unbound = buildMetadata { typeParameters(emptyList()); complete(members) }
        assertFalse(child(unbound).knowsMembers)
        val missingSlot = buildMetadata { complete(members) }
        assertFalse(child(missingSlot).knowsMembers)
        val graph = MetadataBuilder()
        graph.declare(LiveLeaf::class, "Removed", KVariance.INVARIANT)
        assertFalse(child(installed, edges = listOf(graph.parameterType(0, false))).knowsMembers)
    }

    @Test fun inheritedCallablesBindGenericReceiversAndPreserveInstalledBodies() {
        val select: (LiveParent<String>, String) -> String = LiveParent<String>::select
        val reference = select as KFunction<*>
        val installed = parent { owner, slot ->
            add(LiveParent<String>::echo, signature(owner, slot, slot), FUNCTION_DECLARED or FUNCTION_OPEN,
                listOf(LiveLabel("call"))) { it[1] }
            receiver()
            parameter("item", PARAMETER_VALUE, listOf(LiveLabel("argument")))
            annotationType(LiveLabel::class, "api.Mapped\napi.Checked")
            declare(reference, "U", KVariance.OUT)
            bounds(1, slot)
            val methodSlot = parameterType(1, false)
            add(reference, signature(owner, methodSlot, methodSlot), FUNCTION_DECLARED, emptyList()) { it[1] }
            receiver()
            plainParameter("other", PARAMETER_VALUE)
            add(LiveParent<String>::pair, signature(owner, typeOf<Int>(), typeOf<Int>(), typeOf<Int>()),
                FUNCTION_DECLARED, emptyList()) { (it[1] as Int) + (it[2] as Int) }
            receiver()
            plainParameter("a", PARAMETER_VALUE)
            plainParameter("b", PARAMETER_VALUE)
        }
        val result = child(installed)
        val echo = result.functions.getValue(LiveLeaf::echo)
        assertEquals(LiveLeaf::class, echo.container)
        assertFalse(echo.isDeclared)
        assertTrue(echo.isOpen)
        assertEquals(typeOf<(LiveLeaf, String) -> String>(), echo.signature)
        assertEquals(listOf(typeOf<LiveLeaf>(), typeOf<String>()), echo.parameters.map { it.type })
        assertEquals(listOf(null, "item"), echo.parameters.map { it.name })
        assertEquals(listOf(0, 1), echo.parameters.map { it.index })
        assertEquals(listOf(LiveLabel("call")), echo.annotations)
        assertEquals(listOf(LiveLabel("argument")), echo.parameters[1].annotations)
        assertEquals(listOf("api.Mapped", "api.Checked"), result.annotationTypes!!.getValue(LiveLeaf::echo)[LiveLabel::class])
        assertEquals("live", echo.call(LiveLeaf(), "live"))
        assertEquals(7, result.functions.getValue(LiveLeaf::pair).call(LiveLeaf(), 3, 4))
        assertTrue(result.functions.getValue(LiveLeaf::pair).typeParameters.isEmpty())
        val fresh = result.functions.values.single { it.name == "select" }
        val parameter = fresh.typeParameters.single()
        assertNotSame(installed.functions.getValue(reference).typeParameters.single(), parameter)
        assertEquals(KVariance.OUT, parameter.variance)
        assertEquals("U", parameter.name)
        assertEquals(listOf(typeOf<String>()), parameter.upperBounds)
        assertSame(parameter, fresh.returnType.classifier)
        assertEquals(fresh.returnType, fresh.parameters.last().type)
        assertEquals("result", fresh.call(LiveLeaf(), "result"))
        assertFails { (fresh.parameters as MutableList).clear() }
    }

    @Test fun onlyRedundantProjectionsDisappearWhenTheParentIsSubstituted() {
        val key = LiveParent<String>::views
        val installed = parent { owner, slot ->
            val list = projectedClassType(List::class, false, false, intArrayOf(0), KTypeProjection.covariant(slot))
            val map = projectedClassType(Map::class, false, false, intArrayOf(1),
                KTypeProjection.covariant(slot), KTypeProjection.covariant(list))
            add(key, signature(owner, list, map), FUNCTION_DECLARED, emptyList()) { null }
            receiver()
            plainParameter("items", PARAMETER_VALUE)
        }
        for (jvm in listOf(false, true, false)) {
            val flags = CLASS_LINK_MEMBERS or if (jvm) CLASS_JVM_MEMBER_DISPATCH else CLASS_SUBSTITUTE_VARIANCE
            val method = child(installed, flags).functions.getValue(LiveLeaf::views)
            val variance = if (jvm) KVariance.OUT else KVariance.INVARIANT
            val input = method.parameters.last().type
            assertEquals(variance, input.arguments.single().variance)
            assertEquals(typeOf<String>(), input.arguments.single().type)
            val result = method.returnType.arguments
            assertEquals(KTypeProjection.covariant(typeOf<String>()), result.first())
            assertEquals(KTypeProjection(variance, input), result.last())
        }
        assertEquals(KVariance.OUT, installed.functions.getValue(key).returnType.arguments.last().variance)
    }

    @Suppress("REDUNDANT_PROJECTION")
    @Test fun rebindingAMethodParameterRevisitsTheSubstitutedArgument() {
        val select: (LiveParent<List<String>>, List<String>) -> List<String> = LiveParent<List<String>>::select
        val reference = select as KFunction<*>
        val installed = parent { owner, slot ->
            add(LiveParent<List<String>>::echo, signature(owner, slot, slot), FUNCTION_DECLARED, emptyList()) { it[1] }
            receiver()
            plainParameter("item", PARAMETER_VALUE)
            declare(reference, "U", KVariance.INVARIANT)
            bounds(1, slot)
            val item = parameterType(1, false)
            add(reference, signature(owner, item, item), FUNCTION_DECLARED, emptyList()) { it[1] }
            receiver()
            plainParameter("other", PARAMETER_VALUE)

            val copy: KFunction3<LiveParent<List<String>>, List<String>, List<String>, List<String>> =
                LiveParent<List<String>>::copy
            declare(copy, "U", KVariance.INVARIANT)
            bounds(1, slot)
            add(copy, signature(owner, slot, parameterType(1, false), slot), FUNCTION_DECLARED, emptyList()) { it[1] ?: it[2] }
            receiver()
            plainParameter("other", PARAMETER_VALUE)
            plainParameter("fallback", PARAMETER_VALUE)
        }
        for (jvm in listOf(false, true)) {
            val flags = CLASS_LINK_MEMBERS or if (jvm) CLASS_JVM_MEMBER_DISPATCH else CLASS_SUBSTITUTE_VARIANCE
            val builder = MetadataBuilder().apply {
                val value = projectedClassType(List::class, false, false, intArrayOf(0),
                    KTypeProjection.covariant(typeOf<String>()))
                supertypes(listOf(classType(LiveParent::class, false, false, KTypeProjection.invariant(value))))
                complete(declared)
            }
            val table = builder.buildFor(LiveList::class, linkingClass(flags)) { if (it == LiveParent::class) installed else null }
            val methods = table.functions.values.associateBy { it.name }
            assertEquals(KVariance.OUT, methods.getValue("echo").returnType.arguments.single().variance)
            val bound = methods.getValue("select").typeParameters.single().upperBounds.single()
            assertEquals(if (jvm) KVariance.OUT else KVariance.INVARIANT, bound.arguments.single().variance)
            val copy = methods.getValue("copy")
            assertEquals(bound, copy.parameters[1].type)
            assertEquals(bound, copy.returnType)
            assertEquals(listOf(bound), copy.typeParameters.single().upperBounds)
            val items = listOf("linked")
            assertSame(items, copy.call(LiveList(), items, emptyList<String>()))
        }
    }

    @Test fun linkedPropertiesForwardTheirGetterSetterAndDelegateToTheParent() {
        val key = LiveParent<String>::value
        val installed = parent { owner, slot ->
            add(key, signature(owner, slot), FUNCTION_DECLARED, emptyList()) { key.get(it[0] as LiveLeaf) }
            receiver()
            getterAnnotations(listOf(LiveLabel("getter")))
            annotationType(LiveLabel::class, "api.Field")
            delegate { it[0] }
            add(key, signature(owner, slot, typeOf<Unit>()), FUNCTION_SETTER, emptyList()) {
                key.set(it[0] as LiveLeaf, it[1] as String)
            }
            receiver()
            plainParameter("value", PARAMETER_VALUE)
            addPlain(LiveParent<String>::label, FUNCTION_DECLARED, typeOf<String>(), owner, null) { (it[0] as LiveLeaf).label }
            receiver()
        }
        val result = child(installed)
        val row = LiveLeaf()
        val getter = result.functions.getValue(LiveLeaf::value)
        val setter = result.setters.getValue(LiveLeaf::value)
        assertSame(getter.reference, setter.reference)
        assertEquals(listOf(LiveLabel("getter")), getter.getterAnnotations)
        assertSame(row, getter.delegate!!(arrayOf(row)))
        assertEquals(listOf("api.Field"), result.annotationTypes!!.getValue(LiveLeaf::value)[LiveLabel::class])
        assertEquals("initial", getter.call(row))
        assertEquals(Unit, setter.call(row, "next"))
        assertEquals("next", getter.call(row))
        val property = getter.reference as MutablePropertyReference1Impl
        assertEquals("next", property.get(row))
        property.set(row, "third")
        assertEquals("third", row.value)
        val read = result.functions.getValue(LiveLeaf::label).reference as PropertyReference1Impl
        assertEquals("value=third", read.get(row))
        assertNotEquals(getter.parameters.first(), setter.parameters.first())
    }

    @Test fun projectedErasedSlotsKeepDifferentDirectAndDefaultChecks() {
        val descriptors = listOf(
            CharSequence::class to Any::class, CharSequence::class to null,
            null to CharSequence::class, null to null,
        )
        for ((direct, defaults) in descriptors) {
            val installed = parent { owner, slot ->
                add(LiveParent<String>::echo, signature(owner, slot, slot), FUNCTION_DECLARED, emptyList()) { it[1] }
                receiver()
                erasedParameter("item", PARAMETER_VALUE, emptyList(), direct, defaults)
            }
            val call = child(installed).functions.getValue(LiveLeaf::echo)
            val receiver = assertIs<ErasedParameter>(call.parameters[0])
            val value = assertIs<ErasedParameter>(call.parameters[1])
            assertEquals(LiveParent::class.java, receiver.direct)
            assertEquals(LiveParent::class.java, receiver.defaults)
            assertEquals(typeOf<String>(), value.type)
            // An omitted descriptor uses the parent's erased T even after the slot projects to String.
            assertEquals((direct ?: Any::class).java, value.direct)
            assertEquals((defaults ?: Any::class).java, value.defaults)
        }
    }

    @Test fun contextualKeysKeepTheirOwnerMutabilityAndCallSlots() {
        val read = PropertyReference0Impl(LiveParent::class, "code", "getCode(I)I")
        val write = MutablePropertyReference0Impl(LiveParent::class, "entry", "getEntry(I)I")
        val installed = parent { owner, _ ->
            val number = typeOf<Int>()
            for (ref in listOf<KCallable<*>>(read, write)) {
                add(ref, signature(owner, number, number), FUNCTION_DECLARED, emptyList()) { args ->
                    (args[0] as LiveLeaf).past + (args[1] as Int)
                }
                receiver()
                plainParameter("n", PARAMETER_CONTEXT)
            }
            add(write, signature(owner, number, number, typeOf<Unit>()), FUNCTION_SETTER, emptyList()) {
                (it[0] as LiveLeaf).past = (it[2] as Int) - (it[1] as Int)
            }
            receiver()
            plainParameter("n", PARAMETER_CONTEXT)
            plainParameter("value", PARAMETER_VALUE)
        }
        val table = child(installed)
        val leaf = LiveLeaf()
        val writer = table.setters.values.single()
        val entry = assertIs<MutablePropertyReference0Impl>(writer.reference)
        val code = assertIs<PropertyReference0Impl>(table.functions.values.single { it.name == "code" }.reference)
        assertSame(entry, table.functions.getValue(entry).reference)
        for (ref in listOf<CallableReference>(entry, code)) {
            assertEquals(LiveLeaf::class, ref.owner)
            assertEquals(typeOf<LiveLeaf>(), table.functions.getValue(ref).parameters.first().type)
        }
        writer.call(leaf, 2, 13)
        assertEquals(11, leaf.past)
        assertEquals(15, table.functions.getValue(entry).call(leaf, 4))
        assertEquals(16, table.functions.getValue(code).call(leaf, 5))
    }

    @Test fun extensionPropertiesRetainBothTheOwnerAndTheExtensionReceiver() {
        val read = object : PropertyReference2Impl(LiveParent::class.java, "decorate", "decorate(I)I", 0) {
            override fun get(owner: Any?, receiver: Any?) = (owner as LiveLeaf).past + receiver as Int
        }
        val variable = object : MutablePropertyReference2Impl(LiveParent::class.java, "score", "score(I)I", 0) {
            override fun get(owner: Any?, receiver: Any?) = (owner as LiveLeaf).past * (receiver as Int)
            override fun set(owner: Any?, receiver: Any?, value: Any?) {
                (owner as LiveLeaf).past = (value as Int) / (receiver as Int)
            }
        }
        val installed = parent { owner, _ ->
            val number = typeOf<Int>()
            for (ref in listOf<KCallable<*>>(read, variable)) {
                add(ref, signature(owner, number, number), FUNCTION_EXTENSION, emptyList()) { args ->
                    if (ref === read) read.get(args[0], args[1]) else variable.get(args[0], args[1])
                }
                receiver()
                plainParameter(null, PARAMETER_EXTENSION)
            }
            add(variable, signature(owner, number, number, typeOf<Unit>()),
                FUNCTION_EXTENSION or FUNCTION_SETTER, emptyList()) { variable.set(it[0], it[1], it[2]) }
            receiver()
            plainParameter(null, PARAMETER_EXTENSION)
            plainParameter("value", PARAMETER_VALUE)
        }
        val table = child(installed)
        val leaf = LiveLeaf()
        val writer = table.setters.values.single()
        val score = assertIs<MutablePropertyReference2Impl>(writer.reference)
        val decorate = assertIs<PropertyReference2Impl>(table.functions.values.single { it.name == "decorate" }.reference)
        assertEquals(LiveLeaf::class, score.owner)
        assertEquals(LiveLeaf::class, decorate.owner)
        assertTrue(writer.isSetter && writer.isExtension)
        assertEquals(listOf(KParameter.Kind.INSTANCE, KParameter.Kind.EXTENSION_RECEIVER, KParameter.Kind.VALUE),
            writer.parameters.map { it.kind })
        score.set(leaf, 2, 14)
        assertEquals(21, score.get(leaf, 3))
        assertEquals(11, decorate.get(leaf, 4))
        writer.call(leaf, 3, 12)
        assertEquals(4, leaf.past)
        assertEquals(8, table.functions.getValue(score).call(leaf, 2))
        assertEquals(6, table.functions.getValue(decorate).call(leaf, 2))
    }

    @Test fun unprojectableTypeCannotEraseAnOlderUsableTable() {
        val unknown = MetadataBuilder().apply {
            declare(LiveLabel::class, "Foreign", KVariance.OUT)
            bounds(0, typeOf<Any?>())
        }.parameterType(0, false)
        val installed = parent { owner, _ ->
            add(LiveParent<String>::echo, signature(owner, unknown, unknown), FUNCTION_DECLARED, emptyList()) { it[1] }
            receiver()
            plainParameter("item", PARAMETER_VALUE)
        }
        val partial = child(installed) { stale() }
        assertFalse(partial.knowsMembers)
        assertEquals("old", partial.functions.getValue(LiveLeaf::gone).call(LiveLeaf()))
        assertFalse(partial.functions.containsKey(LiveLeaf::echo))
    }

    @Test fun projectedSourceKeysKeepAnUnchangedHandleAndDiscardStaleAnnotations() {
        val installed = parent { owner, _ ->
            addPlain(LiveParent<String>::own, FUNCTION_FINAL or FUNCTION_DECLARED, typeOf<String>(), owner, null) { "new" }
            receiver()
        }
        val ref = LiveLeaf::own
        val updated = child(installed) {
            addPlain(ref, 0, typeOf<String>(), typeOf<LiveLeaf>(), null) { "old" }
            receiver()
            annotationType(LiveLabel::class, "old.Annotation")
        }
        val row = updated.functions.getValue(ref)
        assertSame(ref, row.reference)
        assertEquals("new", row.call(LiveLeaf()))
        assertEquals(emptyMap(), updated.annotationTypes)
        val shadowed = child(installed) {
            addPlain(ref, FUNCTION_DECLARED, typeOf<String>(), typeOf<LiveLeaf>(), null) { "local" }
            receiver()
        }
        assertEquals("local", shadowed.functions.getValue(ref).call(LiveLeaf()))
    }

    @Test fun missingSuperclassesRemainRequiredEvenWhenInterfacesAreMarkers() {
        val table = child(null, flags = CLASS_LINK_MEMBERS or CLASS_MARKER_INTERFACES)
        assertTrue(table.completeness and UNINDEXED_PARENT != 0)
        assertFalse(table.knowsMembers)
    }

    @Test fun anUnlinkedParentAndAMalformedEdgeNeverTriggerLookup() {
        fun builder() = MetadataBuilder().apply { supertypes(listOf(typeOf<LiveParent<String>>())) }
        val table = builder().buildFor(LiveLeaf::class, linkingClass(0)) { error("Unexpected lookup of $it") }
        assertFalse(table.knowsMembers)
        for (edge in listOf(typeOf<LiveLeaf>(), typeOf<Any>())) {
            val child = MetadataBuilder().apply {
                complete(declared)
                supertypes(listOf(edge))
            }
            val result = child.buildFor(LiveLeaf::class, linkingClass(CLASS_LINK_MEMBERS)) {
                error("Unexpected lookup of $it")
            }
            assertFalse(result.knowsMembers)
        }
    }

    @Test fun aPartialJvmParentCannotRetireACompiledFunctionWithAnOpaqueDescriptor() {
        val opaque = object : KFunction<String> by LiveLeaf::own {}
        val original = parent(0) { owner, _ ->
            addPlain(LiveParent<String>::own, FUNCTION_DECLARED, typeOf<String>(), owner, null) { "new" }
            receiver()
        }
        val table = child(original, flags = CLASS_LINK_MEMBERS or CLASS_JVM_MEMBER_DISPATCH) {
            addPlain(opaque, 0, typeOf<String>(), typeOf<LiveLeaf>(), null) { "old" }
            receiver()
        }
        assertFalse(table.knowsFunctions)
        assertEquals("old", table.functions.getValue(opaque).call(LiveLeaf()))
    }

    @Test fun aForeignCallableCannotBeReboundByGuessingItsOwner() {
        val foreign = object : KFunction<String> by LiveParent<String>::own {}
        val original = parent { owner, _ ->
            addPlain(foreign, FUNCTION_PUBLIC or FUNCTION_DECLARED, typeOf<String>(), owner, null) { "new" }
            receiver()
        }
        val result = child(original) { stale() }
        assertFalse(result.knowsMembers)
        assertEquals("old", result.functions.getValue(LiveLeaf::gone).call(LiveLeaf()))
    }
}
