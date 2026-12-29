package io.heapy.reflekt

import io.heapy.reflekt.invocation.GeneratedFunction
import io.heapy.reflekt.invocation.ParameterMetadata
import io.heapy.reflekt.metadata.*
import io.heapy.reflekt.model.*
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.jvm.internal.MutablePropertyReference1Impl
import kotlin.jvm.internal.PropertyReference1Impl
import kotlin.reflect.*
import kotlin.test.*

private interface ReaderPort { fun read(key: String): CharSequence }
private open class ReaderService { open fun read(key: String): String = key }
private class JoinedReader : ReaderPort, ReaderService()

private annotation class ReaderMark(val source: String)

class ProjectedMemberTest {
    private val members = COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES
    private val declared = COMPLETE_DECLARED_FUNCTIONS or COMPLETE_DECLARED_PROPERTIES

    private fun MetadataBuilder.reader(
        type: KClass<*>, label: String, result: KClass<*>, flags: Int,
        method: String = "read", input: KClass<*> = String::class, erasedResult: KClass<*> = result,
    ) {
        val signature = method + "(" + input.java.descriptorString() + ")" + erasedResult.java.descriptorString()
        val key = FunctionReferenceImpl(2, type.java, "read", signature, 0)
        val shape = classType(Function2::class, false, false,
            KTypeProjection.invariant(classType(type, false, false)),
            KTypeProjection.invariant(classType(input, false, false)),
            KTypeProjection.invariant(classType(result, false, false)))
        add(key, shape, flags, listOf(ReaderMark(label))) { label }
        plainParameter(null, PARAMETER_INSTANCE)
        parameter(label, PARAMETER_VALUE, listOf(ReaderMark("parameter-" + label)))
    }

    private fun table(type: KClass<*>, complete: Boolean = true, body: MetadataBuilder.(KClass<*>) -> Unit) =
        buildMetadata {
            typeParameters(emptyList())
            body(type)
            if (complete) complete(members)
        }

    private fun link(
        tables: Map<KClass<*>, ClassMetadata>, jvm: Boolean, replaceable: Boolean = true,
        child: MetadataBuilder.() -> Unit = {},
    ): ClassMetadata {
        val builder = MetadataBuilder()
        builder.supertypes(tables.keys.map { builder.classType(it, false, false) })
        builder.complete(declared)
        builder.child()
        val links = if (replaceable) CLASS_LINK_MEMBERS else 0
        val flags = links or if (jvm) CLASS_JVM_MEMBER_DISPATCH else 0
        return builder.buildFor(JoinedReader::class, linkingClass(flags), tables::get)
    }

    @Test fun anIncompleteParentMayReplaceTheExactSlotWithoutCertifyingOtherRows() {
        for (jvm in listOf(false, true)) {
            val partial = table(ReaderService::class, false) {
                reader(it, "new", String::class, FUNCTION_OPEN or FUNCTION_DECLARED)
            }
            val model = link(mapOf(ReaderService::class to partial), jvm) {
                reader(JoinedReader::class, "old", String::class, FUNCTION_OPEN)
                inheritedFrom(0)
                reader(JoinedReader::class, "unrelated", String::class, FUNCTION_OPEN, input = CharSequence::class)
                inheritedFrom(0)
            }
            assertEquals(2, model.functions.size)
            val actual = model.functions.values.associate { (it.parameters[1] as ParameterMetadata).type.classifier to it.parameters[1].name }
            assertEquals(mapOf<KClassifier?, String?>(String::class to "new", CharSequence::class to "unrelated"), actual)
        }
    }

    @Test fun anIncompleteParentContributesOneCovariantImplementation() {
        val parent = table(ReaderService::class, false) {
            reader(it, "service", String::class, FUNCTION_DECLARED or FUNCTION_OPEN)
        }
        for (jvm in listOf(false, true)) for (tracked in listOf(true, false)) {
            val current = link(mapOf(ReaderService::class to parent), jvm) {
                reader(JoinedReader::class, "frozen", CharSequence::class, FUNCTION_ABSTRACT)
                if (tracked) inheritedFrom(0)
            }
            val fn = current.functions.values.single()
            assertEquals(typeOf<String>(), fn.returnType)
            assertEquals("service", fn.parameters[1].name)
            assertEquals("service", fn.call(JoinedReader(), "key"))
        }
    }

    @Test fun anIncompleteContributorMustSupplyAnInheritableMatchBeforeReplacingAFrozenIntersection() {
        val port = ReaderPort::class to table(ReaderPort::class) {
            reader(it, "port", CharSequence::class, FUNCTION_DECLARED or FUNCTION_ABSTRACT)
        }
        for (jvm in listOf(false, true)) for (reverse in listOf(false, true)) {
            for (visibility in listOf(FUNCTION_PRIVATE, FUNCTION_INTERNAL, FUNCTION_PUBLIC)) {
                val service = ReaderService::class to table(ReaderService::class, complete = false) {
                    val method = if (visibility == FUNCTION_INTERNAL) "read\$producer" else "read"
                    reader(it, "service", String::class, FUNCTION_DECLARED or visibility, method)
                }
                val edges = if (reverse) listOf(service, port) else listOf(port, service)
                val model = link(edges.toMap(), jvm) {
                    reader(JoinedReader::class, "frozen", CharSequence::class, FUNCTION_OPEN)
                    inheritedFrom(0, 1)
                }
                assertFalse(model.knowsFunctions)
                val split = jvm && visibility == FUNCTION_INTERNAL
                val methods = model.functions.values
                assertEquals(if (split) 2 else 1, methods.size)
                val public = methods.single { it.visibility == KVisibility.PUBLIC }
                val expected = when {
                    visibility == FUNCTION_PRIVATE || split -> "frozen"
                    visibility == FUNCTION_INTERNAL -> "port"
                    else -> "service"
                }
                assertEquals(expected, public.parameters.last().name)
                assertEquals(expected, public.call(JoinedReader(), "key"))
                if (split) {
                    val hidden = methods.single { it.visibility == KVisibility.INTERNAL }
                    assertEquals("service", hidden.call(JoinedReader(), "key"))
                }
            }
        }
    }

    private fun linked(
        jvm: Boolean, reverse: Boolean, result: KClass<*> = String::class,
        method: String = "read", visibility: Int = FUNCTION_PUBLIC,
        child: MetadataBuilder.() -> Unit = {},
    ): ClassMetadata {
        val port = ReaderPort::class to table(ReaderPort::class) {
            reader(it, "port", result, FUNCTION_ABSTRACT or FUNCTION_DECLARED or FUNCTION_METHOD_ANNOTATIONS)
        }
        val service = ReaderService::class to table(ReaderService::class) {
            reader(it, "service", String::class, FUNCTION_OPEN or FUNCTION_DECLARED or
                FUNCTION_METHOD_ANNOTATIONS or visibility, method)
        }
        val edges = if (reverse) listOf(service, port) else listOf(port, service)
        return link(edges.toMap(), jvm, child = child)
    }

    private fun checkReader(fn: GeneratedFunction, logical: String, physical: String) {
        assertEquals(typeOf<String>(), fn.returnType)
        assertTrue(fn.isOpen)
        assertFalse(fn.isAbstract)
        assertFalse(fn.isFinal)
        assertEquals(listOf(ReaderMark(physical)), fn.annotations)
        val input = fn.parameters.last() as ParameterMetadata
        assertEquals(1, input.index)
        assertEquals(typeOf<String>(), input.type)
        assertEquals(logical, input.name)
        assertEquals(listOf(ReaderMark("parameter-" + physical)), input.annotations)
        assertEquals(logical, fn.call(JoinedReader(), "key"))
        assertEquals(logical, fn.callBy(mapOf(fn.parameters.first() to JoinedReader(), input to "key")))
    }

    @Test fun equalJvmSlotsKeepTheFirstLogicalInputAndUseTargetSpecificAnnotationSources() {
        for (jvm in listOf(false, true)) for (reverse in listOf(false, true)) {
            val model = linked(jvm, reverse)
            val logical = if (reverse) "service" else "port"
            checkReader(model.functions.values.single(), logical, if (jvm) "service" else logical)
        }
    }

    @Test fun aNarrowerJvmResultWinsInEitherParentOrder() {
        for (jvm in listOf(false, true)) for (reverse in listOf(false, true)) {
            val model = linked(jvm, reverse, CharSequence::class)
            checkReader(model.functions.values.single(), "service", "service")
        }
    }

    @Test fun anUnrecordedBridgeKeepsTheInterfacesAnnotationsAndTheClassModality() {
        val port = ReaderPort::class to table(ReaderPort::class) {
            reader(it, "port", String::class, FUNCTION_DECLARED or FUNCTION_ABSTRACT or FUNCTION_METHOD_ANNOTATIONS,
                erasedResult = CharSequence::class)
        }
        val service = ReaderService::class to table(ReaderService::class) {
            reader(it, "service", String::class, FUNCTION_DECLARED or FUNCTION_OPEN)
        }
        for (jvm in listOf(false, true)) for (reverse in listOf(false, true)) {
            val edges = if (reverse) listOf(service, port) else listOf(port, service)
            val model = link(edges.toMap(), jvm, replaceable = false)
            val logical = if (reverse) "service" else "port"
            checkReader(model.functions.values.single(), logical, logical)

            val linked = link(edges.toMap(), jvm).functions.values.single()
            if (jvm && !reverse) {
                // JoinedReader's real read(String): CharSequence bridge predates these markers.
                assertTrue(linked.isOpen)
                assertEquals(emptyList(), linked.annotations)
                assertEquals(emptyList(), linked.parameters.last().annotations)
            } else checkReader(linked, logical, logical)
        }
    }

    @Test fun aFrozenBridgeSuppliesAnnotationsWithoutReplacingTheUpdatedParentSignature() {
        for (jvm in listOf(false, true)) for (reverse in listOf(false, true)) {
            for (bridge in listOf(String::class, CharSequence::class)) {
                val model = linked(jvm, reverse, CharSequence::class) {
                    reader(JoinedReader::class, "frozen", bridge, FUNCTION_OPEN or FUNCTION_INHERITED_BRIDGE)
                    inheritedFrom(0, 1)
                }
                checkReader(model.functions.values.single(), "service", "frozen")
            }
        }
    }

    @Test fun onlyJvmDispatchDistinguishesInternalMethodsWithTheSameKotlinName() {
        for (reverse in listOf(false, true)) {
            val method = "read\$producer"
            val legacy = linked(false, reverse, method = method, visibility = FUNCTION_INTERNAL)
            val single = legacy.functions.values.single()
            assertEquals(KVisibility.PUBLIC, single.visibility)
            checkReader(single, "port", "port")
            val current = linked(true, reverse, method = method, visibility = FUNCTION_INTERNAL)
            val byVisibility = current.functions.values.associateBy { it.visibility }
            assertEquals(setOf<KVisibility?>(KVisibility.PUBLIC, KVisibility.INTERNAL), byVisibility.keys)
            assertTrue(byVisibility.getValue(KVisibility.PUBLIC).isAbstract)
            checkReader(byVisibility.getValue(KVisibility.INTERNAL), "service", "service")
        }
    }

    private fun MetadataBuilder.property(owner: KClass<*>, origin: String, result: KClass<*>, flags: Int) {
        val key = MutablePropertyReference1Impl(owner.java, "text", "getText()" + result.java.descriptorString(), 0)
        val type = classType(owner, false, false)
        val input = classType(result, false, false)
        val getter = classType(Function1::class, false, false,
            KTypeProjection.invariant(type), KTypeProjection.invariant(input))
        val setter = classType(Function2::class, false, false,
            KTypeProjection.invariant(type), KTypeProjection.invariant(input), KTypeProjection.invariant(typeOf<Unit>()))
        val bits = flags or FUNCTION_METHOD_ANNOTATIONS
        add(key, getter, bits, listOf(ReaderMark(origin))) { origin }
        getterAnnotations(listOf(ReaderMark("get-" + origin)))
        annotationType(ReaderMark::class, "metadata." + origin)
        plainParameter(null, PARAMETER_INSTANCE)
        add(key, setter, bits or FUNCTION_SETTER, listOf(ReaderMark("set-" + origin))) { Unit }
        plainParameter(null, PARAMETER_INSTANCE)
        parameter("slot", PARAMETER_VALUE, listOf(ReaderMark("value-" + origin)))
    }

    @Test fun accessorAvailabilityFollowsTheWinningViewEvenWhenAFrozenWriterExists() {
        val contract = ReaderPort::class to table(ReaderPort::class) {
            val key = PropertyReference1Impl(it.java, "text", "getText()Ljava/lang/String;", 0)
            addPlain(key, FUNCTION_ABSTRACT or FUNCTION_DECLARED, typeOf<String>(), typeOf<ReaderPort>(), null) { "port" }
            plainParameter(null, PARAMETER_INSTANCE)
        }
        val parent = ReaderService::class to table(ReaderService::class) {
            property(it, "parent", String::class, FUNCTION_OPEN or FUNCTION_DECLARED)
        }
        for (jvm in listOf(false, true)) for (readerFirst in listOf(false, true)) {
            val edges = if (readerFirst) listOf(contract, parent) else listOf(parent, contract)
            val model = link(edges.toMap(), jvm) {
                property(JoinedReader::class, "frozen", String::class, FUNCTION_OPEN)
                inheritedFrom(0, 1)
            }
            val getter = model.functions.values.single()
            val mutable = !jvm || !readerFirst
            assertEquals(mutable, getter.reference is KMutableProperty<*>)
            assertEquals(if (mutable) "parent" else "port", getter.call(JoinedReader()))
            if (mutable) {
                val writer = model.setters.values.single()
                assertSame(getter.reference, writer.reference)
                assertEquals(listOf(ReaderMark("set-parent")), writer.annotations)
                assertEquals(Unit, writer.call(JoinedReader(), "text"))
            } else assertTrue(model.setters.isEmpty())
        }
    }

    @Test fun anUnrecordedGetterBridgeUsesTheClassReaderAndKeepsTheReadOnlyView() {
        val contract = ReaderPort::class to table(ReaderPort::class) {
            val key = PropertyReference1Impl(it.java, "text", "getText()Ljava/lang/Object;", 0)
            val flags = FUNCTION_ABSTRACT or FUNCTION_DECLARED or FUNCTION_METHOD_ANNOTATIONS
            add(key, typeOf<(ReaderPort) -> String>(), flags, listOf(ReaderMark("port"))) { "port" }
            getterAnnotations(listOf(ReaderMark("read-port")))
            plainParameter(null, PARAMETER_INSTANCE)
        }
        val parent = ReaderService::class to table(ReaderService::class) {
            property(it, "parent", String::class, FUNCTION_OPEN or FUNCTION_DECLARED)
        }
        for (jvm in listOf(false, true)) for (reverse in listOf(false, true)) {
            val edges = if (reverse) listOf(parent, contract) else listOf(contract, parent)
            val model = link(edges.toMap(), jvm)
            val fn = model.functions.values.single()
            val view = jvm && !reverse
            assertEquals(view, fn.isAbstract)
            assertEquals(view, model.setters.isEmpty())
            assertEquals(!view, fn.reference is KMutableProperty<*>)
            assertEquals(listOf(ReaderMark(if (view) "port" else "parent")), fn.annotations)
            assertEquals(listOf(ReaderMark("get-parent")), fn.getterAnnotations)
        }
    }

    @Test fun functionsCombineOnlyTheModifiersInheritedByTheConsumingCompiler() {
        for (flag in listOf(FUNCTION_INLINE, FUNCTION_EXTERNAL)) for (same in listOf(false, true)) {
            val contract = ReaderPort::class to table(ReaderPort::class) {
                reader(it, "port", if (same) String::class else CharSequence::class,
                    FUNCTION_DECLARED or FUNCTION_ABSTRACT or FUNCTION_INFIX)
            }
            val parent = ReaderService::class to table(ReaderService::class) {
                reader(it, "parent", String::class, FUNCTION_DECLARED or FUNCTION_FINAL or FUNCTION_OPERATOR or flag)
            }
            for (jvm in listOf(false, true)) for (readerFirst in listOf(false, true)) {
                val edges = if (readerFirst) listOf(contract, parent) else listOf(parent, contract)
                val fn = link(edges.toMap(), jvm).functions.values.single()
                assertTrue(fn.isOperator && fn.isInfix && fn.isFinal)
                val fromParent = jvm || !same || !readerFirst
                assertEquals(fromParent && flag == FUNCTION_INLINE, fn.isInline)
                assertEquals(fromParent && flag == FUNCTION_EXTERNAL, fn.isExternal)
                assertFalse(fn.isDeclared || fn.isSuspend || fn.isAbstract)
            }
        }
    }

    @Test fun physicalAccessorsAndDeclarationAnnotationsHaveIndependentOwners() {
        val wide = ReaderPort::class to table(ReaderPort::class) {
            property(it, "contract", Any::class, FUNCTION_ABSTRACT or FUNCTION_DECLARED)
        }
        val narrow = ReaderService::class to table(ReaderService::class) {
            property(it, "base", String::class, FUNCTION_OPEN or FUNCTION_DECLARED)
        }
        for (jvm in listOf(false, true)) for (edges in listOf(listOf(wide, narrow), listOf(narrow, wide))) {
            for (bridge in listOf(null, Any::class, String::class)) {
                val model = link(edges.toMap(), jvm) {
                    if (bridge != null) {
                        property(JoinedReader::class, "child", bridge, FUNCTION_OPEN or FUNCTION_INHERITED_BRIDGE)
                        inheritedFrom(0, 1)
                    }
                }
                val physical = if (bridge == null) "base" else "child"
                val fn = model.functions.values.single()
                val write = model.setters.values.single()
                assertSame(fn.reference, write.reference)
                assertEquals(typeOf<String>(), fn.returnType)
                assertEquals(listOf(ReaderMark("base")), fn.annotations)
                assertEquals(listOf(ReaderMark("get-" + physical)), fn.getterAnnotations)
                assertEquals(listOf(ReaderMark("set-" + physical)), write.annotations)
                val value = write.parameters[1] as ParameterMetadata
                assertEquals(listOf(ReaderMark("value-" + physical)), value.annotations)
                assertEquals(typeOf<String>(), value.type)
                assertEquals(listOf("metadata.base"), model.annotationTypes!!.values.single()[ReaderMark::class])
                assertTrue(fn.isOpen && write.isOpen)
                assertEquals("base", fn.call(JoinedReader()))
                assertEquals(Unit, write.call(JoinedReader(), "changed"))
            }
        }
    }

    @Test fun aMissingContributorRetainsTheFrozenMethodWithoutTakingOverAnOverload() {
        val partial = table(ReaderService::class, false) {
            reader(it, "replacement", String::class, FUNCTION_DECLARED or FUNCTION_OPEN, input = Int::class)
        }
        for (jvm in listOf(false, true)) {
            val model = link(mapOf(ReaderService::class to partial), jvm) {
                reader(JoinedReader::class, "snapshot", String::class, FUNCTION_OPEN)
                inheritedFrom(0)
            }
            val byInput = model.functions.values.associateBy { (it.parameters[1] as ParameterMetadata).type.classifier }
            assertEquals(2, byInput.size)
            checkReader(byInput.getValue(String::class), "snapshot", "snapshot")
            assertEquals("replacement", byInput.getValue(Int::class).call(JoinedReader(), 4))
        }
    }

    @Test fun anyMethodsInvokeTheSuppliedReceiverAndKeepSeparateKeysWhenRebound() {
        val parent = table(ReaderService::class) {
            for (name in listOf("equals", "hashCode", "toString"))
                addAnyMethod(it, name, FUNCTION_DECLARED or FUNCTION_OPEN)
        }
        val model = link(mapOf(ReaderService::class to parent), true)
        val methods = model.functions.values.associateBy { it.name }
        val value = JoinedReader()
        assertEquals(true, methods.getValue("equals").call(value, value))
        assertEquals(false, methods.getValue("equals").call(value, null))
        assertEquals(value.toString(), methods.getValue("toString").call(value))
        assertEquals(value.hashCode(), methods.getValue("hashCode").call(value))
        assertFailsWith<IllegalStateException> {
            MetadataBuilder().addAnyMethod(JoinedReader::class, "clone", FUNCTION_OPEN)
        }
    }

    @Test fun anUnverifiedPeerPreventsReplacingTheMergedRowWithOneCovariantParent() {
        val missing = table(ReaderPort::class, false) {
            reader(it, "hidden", String::class, FUNCTION_DECLARED or FUNCTION_PRIVATE)
        }
        val present = table(ReaderService::class) {
            reader(it, "service", String::class, FUNCTION_DECLARED or FUNCTION_OPEN)
        }
        for (jvm in listOf(false, true)) {
            val model = link(mapOf(ReaderPort::class to missing, ReaderService::class to present), jvm) {
                reader(JoinedReader::class, "frozen", CharSequence::class, FUNCTION_OPEN)
                inheritedFrom(0, 1)
            }
            assertFalse(model.knowsFunctions)
            val row = model.functions.values.single()
            assertEquals(typeOf<CharSequence>(), row.returnType)
            assertEquals("frozen", row.call(JoinedReader(), "key"))
        }
    }

    @Test fun partialEvidenceCannotRetireAnUnrelatedMangledJvmSlot() {
        val parent = table(ReaderService::class, false) {
            reader(it, "new", String::class, FUNCTION_OPEN or FUNCTION_DECLARED, "read\$next")
        }
        for (tracked in listOf(false, true)) {
            val model = link(mapOf(ReaderService::class to parent), true) {
                reader(JoinedReader::class, "existing", String::class, FUNCTION_OPEN, "read\$old")
                if (tracked) inheritedFrom(0)
            }
            assertEquals(listOf("existing", "new"), model.functions.values.map { it.call(JoinedReader(), "key") })
        }
    }

    @Test fun sameResultWithDifferentErasedSignaturesUsesTheContributingEdgeOrder() {
        val contract = ReaderPort::class to table(ReaderPort::class) {
            reader(it, "port", String::class, FUNCTION_ABSTRACT or FUNCTION_DECLARED)
        }
        val parent = ReaderService::class to table(ReaderService::class) {
            reader(it, "service", String::class, FUNCTION_OPEN or FUNCTION_DECLARED, "read\$other")
        }
        for (reverse in listOf(false, true)) {
            val edges = if (reverse) listOf(parent, contract) else listOf(contract, parent)
            val current = link(edges.toMap(), false) {
                // Both JVM signatures project to the same Kotlin slot. Only the second key was present at compile time.
                reader(JoinedReader::class, "old", String::class, FUNCTION_OPEN, if (reverse) "read" else "read\$other")
            }
            val winner = if (reverse) "service" else "port"
            checkReader(current.functions.values.single(), winner, winner)
        }
    }

    @Test fun argumentAnnotationsFollowTheImplementationEvenWithoutMethodAnnotations() {
        fun parent(owner: KClass<*>, origin: String, kind: Int) = table(owner) {
            val key = FunctionReferenceImpl(2, owner.java, "read", "read(Ljava/lang/String;)Ljava/lang/String;", 0)
            val flags = if (owner == ReaderPort::class) FUNCTION_ABSTRACT else FUNCTION_OPEN
            val marks = if (owner == ReaderPort::class) emptyList() else listOf(ReaderMark(origin))
            val receiver = classType(owner, false, false)
            val signature = classType(Function2::class, false, false, KTypeProjection.invariant(receiver),
                KTypeProjection.invariant(typeOf<String>()), KTypeProjection.invariant(typeOf<String>()))
            add(key, signature, flags or FUNCTION_DECLARED, marks) { origin }
            plainParameter(null, PARAMETER_INSTANCE)
            erasedParameter(null, kind, listOf(ReaderMark(origin)), CharSequence::class, Any::class)
        }
        for (kind in listOf(PARAMETER_EXTENSION, PARAMETER_CONTEXT)) {
            val tables = mapOf(ReaderPort::class to parent(ReaderPort::class, "port", kind),
                ReaderService::class to parent(ReaderService::class, "service", kind))
            for (jvm in listOf(false, true)) {
                val fn = link(tables, jvm).functions.values.single()
                assertEquals(emptyList(), fn.annotations)
                val param = fn.parameters[1] as io.heapy.reflekt.invocation.ErasedParameter
                assertNull(param.name)
                assertEquals(listOf(ReaderMark(if (jvm) "service" else "port")), param.annotations)
                assertEquals(CharSequence::class.java, param.direct)
                assertEquals(Any::class.java, param.defaults)
                assertTrue(fn.isOpen)
                assertEquals("port", fn.call(JoinedReader(), "key"))
            }
        }
    }
}
