package io.heapy.reflekt

import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import java.lang.annotation.IncompleteAnnotationException
import java.lang.reflect.InvocationTargetException
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.MutablePropertyReference1Impl
import kotlin.reflect.*
import kotlin.test.*

class ParameterKeysTest {
    @Test fun identityBindingRequiresTheExactKeysPublishedByASharedFunction() {
        val shared = sharedFunctionReference(Owner::class, "write", "write(Ljava/lang/String;)V", 2)
        fun declaration(key: KFunction<*>, generic: Boolean) = buildMetadata {
            if (generic) declare(key, "T", KVariance.INVARIANT)
            add(key, typeOf<(Owner, String) -> Unit>(), FUNCTION_PUBLIC, emptyList(), method.body)
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("value", PARAMETER_VALUE)
        }.functions.getValue(key)
        val fn = declaration(shared, true)
        val published = fn.parameters
        assertTrue(fn.ownsNativeKeys(published))
        assertFalse(fn.ownsNativeKeys(fn.slots))
        assertFalse(fn.ownsNativeKeys(published.toList()))
        val plain = declaration(shared, false)
        assertFalse(plain.ownsNativeKeys(plain.parameters))
        val ordinary = declaration(Owner::write, true)
        assertFalse(ordinary.ownsNativeKeys(ordinary.parameters))
        val obj = Owner("first")
        val args = mapOf(plain.parameters.first() to obj, plain.parameters.last() to "updated")
        assertEquals(Unit, fn.callBy(args))
        assertEquals("updated", obj.field)
    }

    private annotation class Tag(val value: String)
    @Repeatable annotation class Label(val value: String)

    private class Owner(var field: String) {
        fun write(value: String) { field = value }
    }

    private val method = buildMetadata {
        add(Owner::write, typeOf<(Owner, String) -> Unit>(), FUNCTION_PUBLIC, emptyList()) { args ->
            (args[0] as Owner).write(args[1] as String)
        }
        plainParameter(null, PARAMETER_INSTANCE)
        plainParameter("value", PARAMETER_VALUE)
    }.functions.getValue(Owner::write)
    private val slots = method.slots

    private fun reference(mirror: () -> KCallable<*>) = object : CallableReference() {
        override fun computeReflected(): KCallable<*> = mirror()
    }

    private fun keys(inputs: List<KParameter>) = reference {
        object : KCallable<Any?> by method { override val parameters = inputs }
    }

    @Test fun exposedKeysAreAnImmutableSnapshotAndDoNotReplaceTheBinderSlots() {
        val foreign = slots.map { object : KParameter by it {} }.toMutableList()
        val published = ParameterKeys.of(keys(foreign), slots, FUNCTION_PUBLIC)
        val owner = Owner("first")
        val supplied = mapOf<KParameter, Any?>(foreign.first() to owner, foreign.last() to "next")
        assertSame(foreign.first(), published.first())
        assertSame(foreign.last(), published.last())
        foreign.clear()
        assertFails { (published as MutableList<*>).clear() }
        method.dispatchBy<KParameter>(supplied, published, null, true)
        assertEquals("next", owner.field)
        assertSame(slots, method.slots)
        assertFailsWith<IllegalArgumentException> { method.callBy(supplied) }
    }

    @Test fun foreignListsMustIdentifyEverySlotInOrder() {
        val first = slots.first()
        val last = slots.last()
        val wrongKind = object : KParameter by last { override val kind = first.kind }
        val wrongIndex = object : KParameter by last { override val index = first.index }
        for (invalid in listOf(listOf(first), slots + last, listOf(first, wrongKind), listOf(first, wrongIndex))) {
            assertSame(slots, ParameterKeys.of(keys(invalid), slots, 0))
        }
        assertSame(slots, ParameterKeys.of(method, slots, 0))
        assertSame(slots, ParameterKeys.of(Owner::write, slots, 0))
        assertSame(slots, ParameterKeys.of(null, slots, 0))
        assertTrue(ParameterKeys.of(reference { error("empty") }, emptyList(), 0).isEmpty())
    }

    @Test fun unresolvedBoundsLeaveAnIndexedDeclarationUsable() {
        val invalid = reference { throw UninitializedPropertyAccessException("upperBounds") }
        val owner = Owner("start")
        val keys = ParameterKeys.of(invalid, slots, 0)
        method.callBy(mapOf(keys.first() to owner, keys.last() to "finish"))
        assertEquals("finish", owner.field)
        val failure = IllegalStateException("mirror")
        assertSame(failure, assertFails { ParameterKeys.of(reference { throw failure }, slots, 0) })
    }

    @Test fun indexedArrayComponentsSurviveErasedAndNullableMirrorDifferences() {
        val numbers = object : KType by typeOf<Array<Number?>>() {}
        val input = ParameterMetadata(0, "numbers", numbers, PARAMETER_VALUE, emptyList(), Owner::write, false)
        val direct = listOf<KParameter>(input)
        val bound = parameterKeys(direct, Owner("receiver"), -1, false)
        for (parameters in listOf(direct, bound)) {
            for (type in listOf(typeOf<Array<Any?>>(), typeOf<Array<Number>>(), numbers)) {
                val key = object : KParameter by input { override val type = type }
                val result = ParameterKeys.of(keys(listOf(key)), parameters, 0)
                if (type === numbers) assertSame(key, result.single()) else assertSame(parameters, result)
            }
        }
    }

    @Test fun scalarAndOpaqueSlotsDoNotForceALazyMirrorType() {
        val scalar = object : KType by typeOf<String>() {}
        val opaque = object : KType by typeOf<String>() { override val classifier: KClassifier? = null }
        val external = object : KParameter by slots.first() {}
        val key = object : KParameter by external { override val type: KType get() = error("type") }
        for (token in listOf(scalar, opaque, typeOf<Array<String>>())) {
            val slot = ParameterMetadata(0, null, token, PARAMETER_INSTANCE, emptyList(), Owner::write, false)
            assertSame(key, ParameterKeys.of(keys(listOf(key)), listOf(slot), 0).single())
        }
        assertSame(key, ParameterKeys.of(keys(listOf(key)), listOf(external), 0).single())
    }

    @Test fun stdlibOnlyKeysDoNotInitializeMirrorsOrForceMarkedReturnTypes() {
        val unexpected = reference { error("reference") }
        val local = GeneratedFunction(unexpected, method.signature, FUNCTION_MARKED_RETURN, null,
            MethodVariables.Empty, method.body, slots, null, null)
        assertSame(slots, local.parameters)
        assertEquals(typeOf<Unit>(), local.returnType)
        val owner = Owner("first")
        val bound = BoundFunction(local, owner, null, owner, null, unexpected)
        bound.callBy(mapOf(bound.parameters.single() to "next"))
        assertEquals("next", owner.field)
        val property = object : MutablePropertyReference1Impl(Owner::class.java, "field", "getField()Ljava/lang/String;", 0) {
            override fun computeReflected(): KCallable<*> = error("getter")
        }
        val getter = ParameterKeys.getter(property, slots.take(1))
        assertNotEquals(slots.first(), getter.single())
        assertEquals(KParameter.Kind.INSTANCE, getter.single().kind)
    }

    @Test fun settersUseTheirOwnKeysUnlessThePrivateWriterHasNoMethod() {
        val foreign = slots.map { object : KParameter by it {} }
        val writer = object : KMutableProperty.Setter<String>, KFunction<Unit> by Owner::write {
            override val property get() = Owner::field
            override val parameters = foreign
        }
        val handle = reference {
            object : KMutableProperty<String> by Owner::field { override val setter = writer }
        }
        val field = FUNCTION_SETTER or FUNCTION_PRIVATE
        assertSame(slots, ParameterKeys.of(reference { error("no setter") }, slots, field))
        for (bits in listOf(FUNCTION_SETTER, FUNCTION_SETTER or FUNCTION_PROTECTED, field or FUNCTION_SETTER_METHOD)) {
            assertEquals<List<KParameter>>(foreign, ParameterKeys.of(handle, slots, bits))
        }
    }

    @Test fun aPublicAnnotationMustMatchInValueAndOrderBeforeSharingKeys() {
        val first = Label("first")
        val last = Label("last")
        for (tags in listOf(listOf(first), listOf(first, last))) {
            val input = ParameterMetadata(1, "value", typeOf<String>(), PARAMETER_VALUE, tags, Owner::write, false)
            val declared = listOf(slots.first(), input)
            for (bound in listOf(false, true)) {
                val local = if (bound) parameterKeys(declared, Owner("receiver"), 0, false) else declared
                for (other in listOf(emptyList(), listOf(Label("first")), listOf(last), listOf(last, first),
                    listOf(Label("first"), Label("last")))) {
                    val key = object : KParameter by local.last() { override val annotations = other }
                    val foreign = local.dropLast(1) + key
                    val selected = ParameterKeys.of(keys(foreign), local, 0)
                    if (tags == other) assertSame(key, selected.last()) else assertSame(local, selected)
                }
            }
        }
    }

    @Test fun privateAnnotatedParametersKeepTheExpandedListForTheWholeSignature() {
        val tags = listOf(Tag("first"), Tag("second"))
        val value = ParameterMetadata(1, "value", typeOf<String>(), PARAMETER_VALUE, tags, Owner::write, false)
        val declared = listOf(slots.first(), value)
        val bound = parameterKeys(declared, Owner("receiver"), 0, false)
        for (parameters in listOf(declared, bound)) {
            val inputs = parameters.map { object : KParameter by it {
                override val annotations: List<Annotation> get() = error("native annotations")
            } }
            val result = ParameterKeys.of(keys(inputs), parameters, 0)
            assertSame(parameters, result)
            assertEquals<List<Annotation>>(tags, result.last().annotations)
        }
    }

    @Test fun anUnreadableMirrorDoesNotPreventBindingOrHideUnrelatedFailures() {
        val tagged = ParameterMetadata(1, "value", typeOf<String>(), PARAMETER_VALUE,
            listOf(Label("stored")), Owner::write, false)
        val declared = listOf(slots.first(), tagged)
        fun select(failure: Throwable): List<KParameter> {
            val key = object : KParameter by tagged {
                override val annotations: List<Annotation> get() = throw failure
            }
            return ParameterKeys.of(keys(listOf(slots.first(), key)), declared, 0)
        }
        val missing = IncompleteAnnotationException(Label::class.java, "value")
        val owner = Owner("first")
        val container = IllegalAccessError("private repeatable annotation")
        for (error in listOf(missing, InvocationTargetException(missing), InvocationTargetException(container))) {
            val selected = select(error)
            assertSame(declared, selected)
            assertEquals<List<Annotation>>(listOf(Label("stored")), selected.last().annotations)
            method.dispatchBy<KParameter>(mapOf(slots.first() to owner, tagged to "next"), selected, null, true)
            assertEquals("next", owner.field)
        }
        for (failure in listOf(container, InvocationTargetException(IllegalStateException("reader failed")))) {
            assertSame(failure, assertFails { select(failure) })
        }
    }

    @Test fun privateAnnotationsAmongPublicOnesDoNotForceTheNativeReader() {
        val labels = listOf(Label("public"), Tag("private"))
        val tagged = ParameterMetadata(1, "value", typeOf<String>(), PARAMETER_VALUE, labels, Owner::write, false)
        val local = listOf(slots.first(), tagged)
        val key = object : KParameter by tagged {
            override val annotations: List<Annotation> get() = error("private container")
        }
        assertSame(local, ParameterKeys.of(keys(listOf(slots.first(), key)), local, 0))
    }

    @Test fun aDeferredAnnotationReaderIsNotLostOrForcedWhenSelectingKeys() {
        val tagged = ParameterMetadata(1, "value", typeOf<String>(), PARAMETER_VALUE, null,
            reference { error("annotations read during parameter lookup") }, true)
        val declared = listOf(slots.first(), tagged)
        assertSame(declared, ParameterKeys.of(keys(slots), declared, 0))
    }
}
