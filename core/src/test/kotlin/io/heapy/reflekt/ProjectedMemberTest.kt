package io.heapy.reflekt

import io.heapy.reflekt.invocation.GeneratedFunction
import io.heapy.reflekt.invocation.ParameterMetadata
import io.heapy.reflekt.invocation.isOmitted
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

private interface TextPort<T> {
    @get:ReaderMark("old-get")
    @set:ReaderMark("old-set")
    @setparam:ReaderMark("old-value")
    var text: T
}
private open class TextService { open var text = "" }
private class FrozenText : TextPort<String>, TextService()
private interface TextAlias { var text: String }
private class JoinedText : TextPort<String>, TextAlias, TextService()

class ProjectedMemberTest {
    @Test fun aMangledNamesakeCannotStopTheSearchForTheMatchingJvmOverride() {
        val parent = table(ReaderService::class) {
            reader(it, "internal", String::class, FUNCTION_INTERNAL or FUNCTION_DECLARED, "read\$library")
            reader(it, "wide", CharSequence::class, FUNCTION_OPEN or FUNCTION_DECLARED)
            reader(it, "narrow", String::class, FUNCTION_OPEN or FUNCTION_DECLARED)
        }
        val linked = link(mapOf(ReaderService::class to parent), jvm = true)
        val methods = linked.functions.values.associateBy { it.visibility }
        assertEquals(2, linked.functions.size)
        assertEquals("internal", methods.getValue(KVisibility.INTERNAL).call(JoinedReader(), "x"))
        assertEquals("narrow", methods.getValue(KVisibility.PUBLIC).call(JoinedReader(), "x"))
    }

    @Test fun aSyntheticSetterValueDoesNotAcquireTheImplementationsParameterAnnotations() {
        val port = TextAlias::class to table(TextAlias::class) {
            val key = TextAlias::text
            addPlain(key, FUNCTION_ABSTRACT or FUNCTION_DECLARED, typeOf<String>(), typeOf<TextAlias>(), null) { "" }
            plainParameter(null, PARAMETER_INSTANCE)
            addPlain(key, FUNCTION_ABSTRACT or FUNCTION_SETTER, typeOf<Unit>(), typeOf<TextAlias>(), typeOf<String>()) { Unit }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter(null, PARAMETER_VALUE)
        }
        val service = TextService::class to table(TextService::class) {
            property(it, "service", String::class, FUNCTION_OPEN or FUNCTION_DECLARED)
        }
        val linked = link(mapOf(port, service), jvm = true, target = JoinedText::class)
        val value = linked.setters.values.single().parameters.last()
        assertNull(value.name)
        assertTrue(value.annotations.isEmpty())
        assertEquals(typeOf<String>(), value.type)
    }

    private val members = COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES
    private val declared = COMPLETE_DECLARED_FUNCTIONS or COMPLETE_DECLARED_PROPERTIES

    private fun MetadataBuilder.reader(
        type: KClass<*>, label: String, result: KClass<*>, flags: Int,
        method: String = "read", input: KClass<*> = String::class, erasedResult: KClass<*> = result,
        erasedInput: KClass<*> = input,
        annotations: List<Annotation> = listOf(ReaderMark(label)),
        argument: List<Annotation> = listOf(ReaderMark("parameter-" + label)),
    ) {
        val signature = method + "(" + erasedInput.java.descriptorString() + ")" + erasedResult.java.descriptorString()
        val key = FunctionReferenceImpl(2, type.java, "read", signature, 0)
        val shape = classType(Function2::class, false, false,
            KTypeProjection.invariant(classType(type, false, false)),
            KTypeProjection.invariant(classType(input, false, false)),
            KTypeProjection.invariant(classType(result, false, false)))
        add(key, shape, flags, annotations) { label }
        plainParameter(null, PARAMETER_INSTANCE)
        parameter(label, PARAMETER_VALUE, argument)
    }

    private fun table(type: KClass<*>, complete: Boolean = true, body: MetadataBuilder.(KClass<*>) -> Unit) =
        buildMetadata {
            typeParameters(emptyList())
            body(type)
            if (complete) complete(members)
        }

    private fun link(
        tables: Map<KClass<*>, ClassMetadata>, jvm: Boolean, replaceable: Boolean = true,
        target: KClass<*> = JoinedReader::class, child: MetadataBuilder.() -> Unit = {},
    ): ClassMetadata {
        val builder = MetadataBuilder()
        builder.supertypes(tables.keys.map { builder.classType(it, false, false) })
        builder.complete(declared)
        builder.child()
        val links = if (replaceable) CLASS_LINK_MEMBERS else 0
        val flags = links or if (jvm) CLASS_JVM_MEMBER_DISPATCH else 0
        return builder.buildFor(target, linkingClass(flags), tables::get)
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

    @Test fun aPartialParentCanReplaceTheLogicalInputBehindAnUnchangedErasedSlot() {
        val parent = table(ReaderService::class, false) {
            reader(it, "new", String::class, FUNCTION_OPEN or FUNCTION_DECLARED,
                input = Int::class, erasedInput = Any::class)
        }
        for (jvm in listOf(false, true)) {
            val model = link(mapOf(ReaderService::class to parent), jvm) {
                reader(JoinedReader::class, "old", String::class, FUNCTION_OPEN, erasedInput = Any::class)
                inheritedFrom(0)
            }
            assertFalse(model.knowsFunctions)
            val row = model.functions.values.single()
            assertEquals(typeOf<Int>(), row.parameters.last().type)
            assertEquals("new", row.call(JoinedReader(), 42))
        }
    }

    @Test fun aCompleteParentCanWithdrawItsLastContributionToAPartialIntersection() {
        val port = table(ReaderPort::class) {}
        val service = table(ReaderService::class, false) {
            reader(it, "current", String::class, FUNCTION_OPEN or FUNCTION_DECLARED)
        }
        for (jvm in listOf(false, true)) {
            val model = link(mapOf(ReaderPort::class to port, ReaderService::class to service), jvm) {
                reader(JoinedReader::class, "old", CharSequence::class, FUNCTION_OPEN)
                inheritedFrom(0, 1)
            }
            assertFalse(model.knowsFunctions)
            val row = model.functions.values.single()
            assertEquals(typeOf<String>(), row.returnType)
            checkReader(row, "current", "current")
        }
    }

    @Test fun emptyOrUnmappedContributorPositionsNeverCertifyAReplacement() {
        val parent = table(ReaderService::class) {
            reader(it, "unverified", String::class, FUNCTION_OPEN or FUNCTION_DECLARED)
        }
        for (jvm in listOf(false, true)) for (edges in listOf(intArrayOf(), intArrayOf(0, 1))) {
            val model = link(mapOf(ReaderService::class to parent), jvm) {
                reader(JoinedReader::class, "frozen", String::class, FUNCTION_OPEN)
                inheritedFrom(*edges)
            }
            checkReader(model.functions.values.single(), "frozen", "frozen")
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

    @Test fun aMatchingParentCannotReplaceADeclarationOrAnUnverifiedIntersection() {
        val service = ReaderService::class to table(ReaderService::class) {
            reader(it, "parent", String::class, FUNCTION_DECLARED or FUNCTION_OPEN)
            reader(it, "overload", String::class, FUNCTION_DECLARED or FUNCTION_OPEN, input = CharSequence::class)
        }
        val missing = ReaderPort::class to table(ReaderPort::class, complete = false) {}
        for (jvm in listOf(false, true)) for (local in listOf(true, false)) {
            val parents: Map<KClass<*>, ClassMetadata> = if (local) mapOf(service) else mapOf(service, missing)
            val model = link(parents, jvm) {
                val flags = if (local) FUNCTION_DECLARED else 0
                reader(JoinedReader::class, "child", String::class, FUNCTION_OPEN or flags)
                if (!local) inheritedFrom(0, 1)
            }
            assertEquals(local, model.knowsFunctions)
            val methods = model.functions.values
            assertEquals(2, methods.size)
            val own = methods.single { it.parameters[1].type == typeOf<String>() }
            assertEquals(local, own.isDeclared)
            checkReader(own, "child", "child")
            val overload = methods.single { it.parameters[1].type == typeOf<CharSequence>() }
            assertEquals("overload", overload.call(JoinedReader(), "key"))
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

    private interface Request {
        fun echo(input: String): String
    }
    private open class Handler {
        open fun echo(input: String): String = input
    }
    private class JoinedHandler : Request, Handler()

    @Test fun projectedCallsUseTheClassReceiverEvenForAnInterfaceSignature() {
        var entries = 0
        val contract = Request::class to table(Request::class) {
            add(Request::echo, typeOf<(Request, String) -> String>(), FUNCTION_ABSTRACT or FUNCTION_DECLARED, emptyList()) {
                (it[0] as Request).echo(it[1] as String)
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("input", PARAMETER_VALUE)
        }
        val implementation = Handler::class to table(Handler::class) {
            add(Handler::echo, typeOf<(Handler, String) -> String>(), FUNCTION_OPEN or FUNCTION_DECLARED, emptyList()) {
                (it[0] as Handler).echo(it[1] as String)
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("input", PARAMETER_VALUE)
        }
        val other = object : Request {
            override fun echo(input: String): String = input.also { entries++ }
        }
        val throwing = object : Handler() {
            override fun echo(input: String): String = throw IllegalArgumentException(input)
        }
        for (jvm in listOf(false, true)) for (edges in listOf(listOf(contract, implementation), listOf(implementation, contract))) {
            val model = link(edges.toMap(), jvm, target = JoinedHandler::class)
            val fn = model.functions.values.single()
            assertEquals(typeOf<JoinedHandler>(), fn.parameters.first().type)
            for (named in listOf(false, true)) {
                fun call(receiver: Any?) = if (named)
                    fn.callBy(mapOf(fn.parameters.first() to receiver, fn.parameters.last() to "test"))
                else fn.call(receiver, "test")
                assertEquals("test", call(JoinedHandler()))
                assertEquals("test", call(Handler()))
                assertFailsWith<NullPointerException> { call(null) }
                assertFailsWith<IllegalArgumentException> { call(other) }
                assertEquals(0, entries)
                val failure = assertFailsWith<java.lang.reflect.InvocationTargetException> { call(throwing) }
                assertEquals("test", assertIs<IllegalArgumentException>(failure.cause).message)
            }
        }
    }

    private interface Route {
        fun echo(input: String = "current"): String = input
    }
    private class LocalRoute : Route

    @Test fun anInstalledInterfaceKeepsTheFrozenForwardersReceiverOnlyForSuppliedCalls() {
        var entries = 0
        val sibling = object : Route {
            override fun echo(input: String): String = input.also { entries++ }
        }
        val parent = table(Route::class) {
            add(Route::echo, typeOf<(Route, String) -> String>(), FUNCTION_OPEN or FUNCTION_DECLARED, emptyList()) {
                val route = it[0] as Route
                if (isOmitted(it[1])) route.echo() else route.echo(it[1] as String)
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("current", PARAMETER_VALUE or PARAMETER_OPTIONAL)
        }
        for (jvm in listOf(false, true)) {
            val model = link(mapOf(Route::class to parent), jvm, target = LocalRoute::class) {
                add(LocalRoute::echo, typeOf<(LocalRoute, String) -> String>(), FUNCTION_OPEN, emptyList()) { "old" }
                erasedParameter(null, PARAMETER_INSTANCE, emptyList(), LocalRoute::class, Route::class)
                plainParameter("old", PARAMETER_VALUE)
            }
            val fn = model.functions.values.single()
            val (receiver, input) = fn.parameters
            assertEquals("current", input.name)
            assertEquals("ok", fn.call(LocalRoute(), "ok"))
            assertFailsWith<NullPointerException> { fn.call(null, "wrong") }
            assertFailsWith<IllegalArgumentException> { fn.call(sibling, "wrong") }
            assertFailsWith<IllegalArgumentException> { fn.callBy(mapOf(receiver to sibling, input to "wrong")) }
            assertEquals(0, entries)
            assertEquals("current", fn.callBy(mapOf(receiver to sibling)))
            assertEquals(1, entries)
            entries = 0
        }
    }

    @Test fun equalJvmSlotsKeepTheFirstLogicalInputAndUseTargetSpecificAnnotationSources() {
        for (jvm in listOf(false, true)) for (reverse in listOf(false, true)) {
            val model = linked(jvm, reverse)
            val logical = if (reverse) "service" else "port"
            checkReader(model.functions.values.single(), logical, if (jvm) "service" else logical)
        }
    }

    @Test fun matchingParentImplementationsNeverEvaluatesTheDiscardedAnnotations() {
        for (jvm in listOf(false, true)) for (reverse in listOf(false, true)) {
            val calls = mutableListOf<String>()
            fun source(type: KClass<*>, label: String, flags: Int) = type to table(type) { owner ->
                fun note(kind: String) = deferredAnnotations(false, false) {
                    val value = "$label-$kind"
                    calls.add(value)
                    listOf(ReaderMark(value))
                }
                reader(owner, label, String::class, flags or FUNCTION_DECLARED,
                    annotations = note("method"), argument = note("input"))
            }
            val port = source(ReaderPort::class, "port", FUNCTION_ABSTRACT or FUNCTION_METHOD_ANNOTATIONS)
            val service = source(ReaderService::class, "service", FUNCTION_OPEN)
            val edges = if (reverse) listOf(service, port) else listOf(port, service)
            val row = link(edges.toMap(), jvm).functions.values.single()
            val logical = if (reverse) "service" else "port"
            val physical = if (jvm) "service" else logical
            assertEquals(logical, row.parameters.last().name)
            assertEquals(logical, row.call(JoinedReader(), "key"))
            assertTrue(calls.isEmpty())
            assertEquals(ReaderMark("$physical-input"), row.parameters.last().annotations.single())
            assertEquals(listOf("$physical-input"), calls)
            assertEquals(ReaderMark("$physical-method"), row.annotations.single())
            assertEquals(listOf("$physical-input", "$physical-method"), calls)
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

    @Test fun aLocalDeclarationHidesAnInternalNamesakeEvenAcrossDifferentJvmKeys() {
        val service = table(ReaderService::class, false) {
            reader(it, "hidden", CharSequence::class, FUNCTION_INTERNAL or FUNCTION_DECLARED, "read\$producer")
            reader(it, "overload", String::class, FUNCTION_INTERNAL or FUNCTION_DECLARED,
                "read\$producer", input = Int::class)
        }
        for (jvm in listOf(false, true)) {
            val model = link(mapOf(ReaderService::class to service), jvm) {
                reader(JoinedReader::class, "local", String::class, FUNCTION_DECLARED)
            }
            assertFalse(model.knowsFunctions)
            val methods = model.functions.values.associateBy { it.parameters[1].name }
            assertEquals(setOf<String?>("local", "overload"), methods.keys)
            val local = methods.getValue("local")
            assertTrue(local.isDeclared)
            assertEquals("local", local.call(JoinedReader(), "key"))
            assertEquals(listOf(ReaderMark("local")), local.annotations)
            val inherited = methods.getValue("overload")
            assertFalse(inherited.isDeclared)
            assertEquals(KVisibility.INTERNAL, inherited.visibility)
            assertEquals("overload", inherited.call(JoinedReader(), 6))
        }
    }

    private fun MetadataBuilder.property(
        owner: KClass<*>, origin: String, result: KClass<*>, flags: Int, erased: KClass<*> = result,
        writerFlags: Int = flags,
    ) {
        val key = MutablePropertyReference1Impl(owner.java, "text", "getText()" + erased.java.descriptorString(), 0)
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
        add(key, setter, writerFlags or FUNCTION_METHOD_ANNOTATIONS or FUNCTION_SETTER,
            listOf(ReaderMark("set-" + origin))) { Unit }
        plainParameter(null, PARAMETER_INSTANCE)
        parameter("slot", PARAMETER_VALUE, listOf(ReaderMark("value-" + origin)))
    }

    @Test fun anInheritedPrivateWriterRemainsRestrictedWhenItsVisibilityIsUnknown() {
        for ((flags, visibility) in mapOf(FUNCTION_PRIVATE to KVisibility.PRIVATE,
            FUNCTION_PROTECTED to KVisibility.PROTECTED, FUNCTION_INTERNAL to KVisibility.INTERNAL,
            FUNCTION_PUBLIC to KVisibility.PUBLIC)) {
            val parent = table(ReaderService::class) {
                property(it, "parent", String::class, FUNCTION_DECLARED, writerFlags = FUNCTION_DECLARED or flags)
            }
            val original = parent.setters.values.single()
            assertEquals(visibility, original.visibility)
            for (jvm in listOf(false, true)) {
                val child = link(mapOf(ReaderService::class to parent), jvm)
                val writer = child.setters.values.single()
                assertEquals(if (!jvm && visibility == KVisibility.PRIVATE) null else visibility, writer.visibility)
                assertEquals(original.requiresAccess(false), writer.requiresAccess(false))
                if (visibility == KVisibility.PRIVATE) assertTrue(writer.requiresAccess(false))
            }
        }
    }

    private fun textParents(reverse: Boolean = false): Map<KClass<*>, ClassMetadata> {
        val port = TextPort::class to table(TextPort::class) {
            property(it, "new", String::class, FUNCTION_DECLARED or FUNCTION_ABSTRACT, erased = Any::class)
        }
        val service = TextService::class to table(TextService::class) {
            property(it, "implementation", String::class, FUNCTION_DECLARED or FUNCTION_OPEN)
        }
        return if (reverse) mapOf(service, port) else mapOf(port, service)
    }

    @Test fun anUnindexedWriterBridgeUsesTheOriginalSetterAndValueButKeepsTheInstalledProperty() {
        for (reverse in listOf(false, true)) for (replaceable in listOf(false, true)) {
            val model = link(textParents(reverse), jvm = true, replaceable = replaceable, target = FrozenText::class)
            val property = model.functions.values.single()
            val writer = model.setters.values.single()
            val logical = if (reverse) "implementation" else "new"
            val frozen = replaceable && !reverse
            assertSame(property.reference, writer.reference)
            assertEquals(listOf(ReaderMark(logical)), property.annotations)
            assertEquals(listOf("metadata.$logical"), model.annotationTypes!!.values.single()[ReaderMark::class])
            assertEquals(listOf(ReaderMark(if (frozen) "old-get" else "get-$logical")), property.getterAnnotations)
            assertEquals(listOf(ReaderMark(if (frozen) "old-set" else "set-$logical")), writer.annotations)
            val argument = writer.parameters.last()
            assertEquals(listOf(ReaderMark(if (frozen) "old-value" else "value-$logical")), argument.annotations)
            assertEquals(typeOf<String>(), argument.type)
            assertEquals("slot", argument.name)
            assertEquals(!reverse, property.isAbstract)
            assertEquals(!reverse, writer.isAbstract)
        }
    }

    @Test fun aWriterAloneCanMarkAnIndexedPropertyBridge() {
        for (indexed in listOf(false, true)) {
            val model = link(textParents(), jvm = true, target = FrozenText::class) {
                val flags = if (indexed) FUNCTION_INHERITED_BRIDGE else 0
                property(FrozenText::class, "frozen", String::class, FUNCTION_OPEN, Any::class, FUNCTION_OPEN or flags)
                inheritedFrom(0, 1)
            }
            val property = model.functions.values.single()
            val setter = model.setters.values.single()
            assertEquals(listOf(ReaderMark("new")), property.annotations)
            assertEquals(listOf(ReaderMark(if (indexed) "get-frozen" else "old-get")), property.getterAnnotations)
            assertEquals(listOf(ReaderMark(if (indexed) "set-frozen" else "old-set")), setter.annotations)
            assertEquals(listOf(ReaderMark(if (indexed) "value-frozen" else "old-value")), setter.parameters[1].annotations)
        }
    }

    @Test fun anAbstractAliasDoesNotHideTheClassImplementationBehindAnErasedBridge() {
        val parents = textParents()
        val alias = table(TextAlias::class) {
            property(it, "alias", String::class, FUNCTION_DECLARED or FUNCTION_ABSTRACT)
        }
        val port = TextPort::class to parents.getValue(TextPort::class)
        val service = TextService::class to parents.getValue(TextService::class)
        for (first in listOf(false, true)) {
            val peer = TextAlias::class to alias
            val order = if (first) listOf(port, peer, service) else listOf(port, service, peer)
            val model = link(order.toMap(), jvm = true, target = JoinedText::class)
            val read = model.functions.values.single()
            val write = model.setters.values.single()
            assertEquals(listOf(ReaderMark("new")), read.annotations)
            assertEquals(listOf(ReaderMark("old-get")), read.getterAnnotations)
            assertEquals(listOf(ReaderMark("old-set")), write.annotations)
            assertEquals(listOf(ReaderMark("old-value")), write.parameters[1].annotations)
        }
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

    private interface Identity {
        override fun equals(other: Any?): Boolean
    }
    private interface Alias : Identity
    private abstract class Item : Identity
    private abstract class Child : Item()
    private abstract class Label
    private abstract class LabelItem : Label(), Identity
    private abstract class NamedItem : Identity, Label()

    @Test fun objectDispatchAndAbstractInterfaceMetadataFollowTheInstalledParent() {
        val tags = listOf(ReaderMark("method"))
        val values = listOf(ReaderMark("input"))
        val contract = table(Identity::class) {
            add(Identity::equals, typeOf<(Identity, Any?) -> Boolean>(), FUNCTION_ABSTRACT or FUNCTION_DECLARED, tags) {
                (it[0] as Identity).equals(it[1])
            }
            annotationType(ReaderMark::class, "metadata.identity")
            plainParameter(null, PARAMETER_INSTANCE)
            parameter("other", PARAMETER_VALUE, values)
        }
        for (jvm in listOf(false, true)) {
            val face = link(mapOf(Identity::class to contract), jvm, target = Alias::class)
            val iface = face.functions.values.single()
            assertEquals(jvm, iface.isOpen)
            assertEquals(!jvm, iface.isAbstract)
            assertEquals(tags, iface.annotations)
            assertEquals(values, iface.parameters.last().annotations)
            assertFailsWith<IllegalArgumentException> { iface.call(1, 1) }
            val item = link(mapOf(Identity::class to contract), jvm, target = Item::class) { typeParameters(emptyList()) }
            val child = link(mapOf(Item::class to item), jvm, target = Child::class)
            val label = table(Label::class) { addAnyMethod(it, "equals", FUNCTION_OPEN) }
            val base = Label::class to label
            val faceRow = Identity::class to contract
            for ((type, rows) in listOf(LabelItem::class to mapOf(base, faceRow), NamedItem::class to mapOf(faceRow, base))) {
                val method = link(rows, jvm, target = type).functions.values.single()
                assertEquals(jvm, method.isOpen)
                assertEquals(!jvm, method.isAbstract)
                assertEquals(true, method.call(1, 1))
            }
            for (model in listOf(item, child)) {
                val fn = model.functions.values.single()
                assertEquals(jvm, fn.isOpen)
                assertEquals(!jvm, fn.isAbstract)
                assertEquals(if (jvm) emptyList() else tags, fn.annotations)
                val (self, other) = fn.parameters
                assertEquals(if (jvm) emptyList() else values, other.annotations)
                assertEquals(!jvm, model.annotationTypes?.get(fn.reference)?.containsKey(ReaderMark::class) == true)
                assertEquals(true, fn.call(1, 1))
                assertEquals(false, fn.callBy(mapOf(self to 1, other to 2)))
                assertFailsWith<NullPointerException> { fn.call(null, null) }
            }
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

    @Test fun aFrozenRowCannotCertifyTheRemovalOfAnotherErasedKey() {
        val unknown = table(ReaderPort::class, complete = false) {}
        for (jvm in listOf(false, true)) for (intersection in listOf(false, true)) {
            val model = link(mapOf(ReaderPort::class to unknown), jvm) {
                reader(JoinedReader::class, "frozen", CharSequence::class, FUNCTION_OPEN)
                if (intersection) inheritedFrom(0)
                reader(JoinedReader::class, "specialized", String::class, FUNCTION_OPEN)
            }
            assertFalse(model.knowsFunctions)
            val slots = model.functions.values.associateBy { it.returnType }
            assertEquals(2, slots.size)
            val owner = JoinedReader()
            assertEquals("frozen", slots.getValue(typeOf<CharSequence>()).call(owner, "key"))
            assertEquals("specialized", slots.getValue(typeOf<String>()).call(owner, "key"))
        }
    }

    @Test fun sharedGetterKeysKeepTheSelectedReadersMarkersAndItsWriterType() {
        val contract = TextPort::class to table(TextPort::class) {
            property(it, "contract", CharSequence::class, FUNCTION_DECLARED or FUNCTION_ABSTRACT, erased = Any::class)
        }
        val service = TextService::class to table(TextService::class) {
            property(it, "service", String::class, FUNCTION_DECLARED or FUNCTION_OPEN, erased = Any::class)
        }
        for (jvm in listOf(false, true)) for (reverse in listOf(false, true)) {
            val edges = if (reverse) listOf(service, contract) else listOf(contract, service)
            val model = link(edges.toMap(), jvm, target = FrozenText::class)
            val getter = model.functions.values.single()
            val setter = model.setters.values.single()
            val wide = !jvm && !reverse
            val selected = if (wide) "contract" else "service"
            val token = if (wide) typeOf<CharSequence>() else typeOf<String>()
            assertEquals(token, getter.returnType)
            assertEquals(listOf(ReaderMark(selected)), getter.annotations)
            assertEquals(listOf("metadata.$selected"), model.annotationTypes!!.getValue(getter.reference)[ReaderMark::class])
            assertEquals(listOf(ReaderMark("get-$selected")), getter.getterAnnotations)
            assertEquals(selected, getter.call(FrozenText()))
            assertSame(getter.reference, setter.reference)
            assertEquals(token, setter.parameters.last().type)
            assertEquals(listOf(ReaderMark("set-$selected")), setter.annotations)
            assertEquals(listOf(ReaderMark("value-$selected")), setter.parameters.last().annotations)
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
