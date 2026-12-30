package io.heapy.reflekt

import io.heapy.reflekt.access.*
import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.*
import java.util.concurrent.Callable
import kotlin.jvm.internal.MutablePropertyReference
import kotlin.jvm.internal.MutablePropertyReference2Impl
import kotlin.jvm.internal.PropertyReference1Impl
import kotlin.reflect.*
import kotlin.test.*

private const val versionLabel = "1"
private annotation class Label(val site: String)

private class Cell(var text: String) {
    lateinit var late: String
    val size get() = text.length
    val storage = lazy { text }
    val cached by storage
    private var secret = "hidden"
    private fun read() = secret

    var String.decorated: String
        get() = this + text
        set(value) { text = this + value }

    companion object {
        val hidden = Cell::secret
        val reader = Cell::read
    }
}

// Kotlin source cannot take an unbound reference to a member extension.
private object Decorated : MutablePropertyReference2Impl(
    Cell::class.java, "decorated", "getDecorated(Ljava/lang/String;)Ljava/lang/String;", 0,
) {
    override fun get(owner: Any?, prefix: Any?): Any = with(owner as Cell) { (prefix as String).decorated }
    override fun set(owner: Any?, prefix: Any?, value: Any?) {
        with(owner as Cell) { (prefix as String).decorated = value as String }
    }
}

private fun MetadataBuilder.property(
    property: KMutableProperty1<Cell, String>,
    flags: Int = FUNCTION_PUBLIC,
    writer: Int = FUNCTION_PUBLIC,
    slot: Int = PARAMETER_INSTANCE,
) {
    add(property, typeOf<(Cell) -> String>(), flags, listOf(Label("property"))) { property.get(it[0] as Cell) }
    getterAnnotations(listOf(Label("getter")))
    plainParameter(null, slot)
    add(property, typeOf<(Cell, String) -> Unit>(), FUNCTION_SETTER or writer, listOf(Label("setter"))) {
        property.set(it[0] as Cell, it[1] as String)
    }
    plainParameter(null, slot)
    plainParameter("value", PARAMETER_VALUE)
}

class ContractProvider : ReflektIndex {
    override fun formatVersion() = IndexFormat.VERSION

    override fun register(sink: IndexSink) {
        sink.addProperty(::versionLabel) { builder ->
            builder.add(::versionLabel, typeOf<() -> String>(), FUNCTION_CONST, emptyList()) { versionLabel }
        }
        sink.addType(Cell::class, "", "", null, CLASS_FINAL, null) { builder ->
            builder.property(Cell::text)
            builder.property(Cell::late, FUNCTION_LATEINIT, FUNCTION_PRIVATE)
            builder.property(Cell.hidden, FUNCTION_PRIVATE or FUNCTION_ACCESS_MASK, FUNCTION_PROTECTED)
            builder.add(Cell::cached, typeOf<(Cell) -> String>(), FUNCTION_FIELD, emptyList()) {
                (it[0] as Cell).cached
            }
            builder.plainParameter(null, PARAMETER_INSTANCE)
            builder.delegate { (it[0] as Cell).storage }
            builder.add(Cell.reader, typeOf<(Cell) -> String>(), FUNCTION_PRIVATE, emptyList()) {
                Cell.reader(it[0] as Cell)
            }
            builder.plainParameter(null, PARAMETER_INSTANCE)
            builder.add(Decorated, typeOf<(Cell, String) -> String>(), FUNCTION_EXTENSION, emptyList()) {
                Decorated.get(it[0], it[1])
            }
            builder.plainParameter(null, PARAMETER_INSTANCE)
            builder.plainParameter(null, PARAMETER_EXTENSION)
            builder.add(Decorated, typeOf<(Cell, String, String) -> Unit>(), FUNCTION_SETTER or FUNCTION_EXTENSION,
                emptyList()) { Decorated.set(it[0], it[1], it[2]) }
            builder.plainParameter(null, PARAMETER_INSTANCE)
            builder.plainParameter(null, PARAMETER_EXTENSION)
            builder.plainParameter("value", PARAMETER_VALUE)
            builder.complete(COMPLETE_PROPERTIES or COMPLETE_FUNCTIONS)
        }
    }
}

class PropertyContractTest {
    private val table get() = assertNotNull(indexedEntry(Cell::class)).details

    @Test fun basePropertyAccessorsDoNotResolveAnOwnerOrProbeTheIndex() {
        val read = IllegalStateException("getter")
        val write = IllegalStateException("setter")
        val property = object : MutablePropertyReference() {
            override fun computeReflected(): KCallable<*> = this
            override fun getOwner(): KDeclarationContainer = error("No JVM owner")
            override val getter: KProperty.Getter<Any?> get() = throw read
            override val setter: KMutableProperty.Setter<Any?> get() = throw write
        }
        assertSame(read, assertFailsWith<IllegalStateException> { indexedGetter(property) })
        assertSame(write, assertFailsWith<IllegalStateException> { indexedSetter(property) })
    }

    @Test fun erasedGetterAndSetterPreserveTheArityAndTheTypedResult() {
        val owner = Cell("first")
        val bound = owner::text
        val zero = assertIs<KProperty0.Getter<String>>(indexedGetter(bound))
        val writeZero: (String) -> Any? = assertIs<KMutableProperty0.Setter<String>>(indexedSetter(bound))
        assertEquals("first", zero())
        assertEquals("first", zero.callBy(emptyMap()))
        assertSame(Unit, writeZero("second"))
        assertEquals("second", zero())

        val member = Cell::text
        val one = assertIs<KProperty1.Getter<Cell, String>>(indexedGetter(member))
        val writeOne: (Cell, String) -> Any? = assertIs<KMutableProperty1.Setter<Cell, String>>(indexedSetter(member))
        assertSame(Unit, writeOne(owner, "third"))
        assertEquals("third", one(owner))

        val two = assertIs<KProperty2.Getter<Cell, String, String>>(indexedGetter(Decorated))
        val writeTwo: (Cell, String, String) -> Any? =
            assertIs<KMutableProperty2.Setter<Cell, String, String>>(indexedSetter(Decorated))
        assertEquals("prefixthird", two(owner, "prefix"))
        assertSame(Unit, writeTwo(owner, "#", "fourth"))
        assertEquals("#fourth", owner.text)
        val keys = two.parameters
        assertEquals("!#fourth", two.callBy(mapOf(keys[0] to owner, keys[1] to "!")))
    }

    @Test fun typedInvocationResolvesTheDescriptorBeforeEnteringThePropertyBody() {
        val owner = Cell("cold")
        val zero = owner::text
        val one = Cell::text
        var reads = 0
        fun pending(target: KFunction<*>) = lazy { reads++; target }
        val getter0 = assertIs<KProperty0.Getter<String>>(readMember(zero, pending(indexedGetter(zero))))
        val setter0 = assertIs<KMutableProperty0.Setter<String>>(writeMember(zero, pending(indexedSetter(zero))))
        val getter1 = assertIs<KProperty1.Getter<Cell, String>>(readMember(one, pending(indexedGetter(one))))
        val setter1 = assertIs<KMutableProperty1.Setter<Cell, String>>(writeMember(one, pending(indexedSetter(one))))
        val getter2 = assertIs<KProperty2.Getter<Cell, String, String>>(readMember(Decorated, pending(indexedGetter(Decorated))))
        val setter2 = assertIs<KMutableProperty2.Setter<Cell, String, String>>(writeMember(Decorated, pending(indexedSetter(Decorated))))
        assertEquals(0, reads)
        setter0("zero")
        assertEquals("zero", getter0())
        assertEquals(2, reads)
        setter1(owner, "one")
        assertEquals("one", getter1(owner))
        assertEquals(4, reads)
        setter2(owner, "*", "two")
        assertEquals("#*two", getter2(owner, "#"))
        assertEquals("*two", getter0())
        assertEquals(6, reads)
        val failure = IllegalStateException("declaration")
        val rejected = assertIs<KMutableProperty0.Setter<String>>(writeMember(zero, lazy { throw failure }))
        assertSame(failure, assertFailsWith<IllegalStateException> { rejected("unreachable") })
        assertEquals("*two", owner.text)
    }

    @Test fun equalAccessorKeysSurviveReadbackAndKeepGetterAndSetterAnnotationsSeparate() {
        val owner = Cell("one")
        val ref = Cell::text
        val getter = indexedGetter1(ref)
        val setter = indexedSetter1(ref)
        val alias = indexedGetter1(Cell::text)
        assertEquals("<get-text>", getter.name)
        assertEquals("<set-text>", setter.name)
        assertTrue(getter.equals(getter))
        assertTrue(setter.equals(setter))
        assertEquals(getter, alias)
        assertFalse(getter.equals(setter))
        assertFalse(setter.equals(getter))
        assertFalse(getter.equals(ref))
        assertFalse(getter.equals(indexedGetter1(Cell::late)))
        assertEquals(ref.hashCode(), getter.hashCode())
        assertEquals(listOf<Annotation>(Label("getter")), getter.annotations)
        assertEquals(listOf<Annotation>(Label("setter")), setter.annotations)
        assertSame(getter.parameters, getter.parameters)
        assertEquals(getter.parameters, alias.parameters)
        assertNotEquals(getter.parameters.first(), setter.parameters.first())
        val value = setter.parameters.last()
        setter.callBy(mapOf(setter.parameters.first() to owner, value to "updated"))
        assertEquals("updated", getter.callBy(mapOf(alias.parameters.single() to owner)))
    }

    @Test fun equivalentAccessorsFromAnotherImplementationSharePropertyIdentity() {
        val ref = Cell::text
        val getter = indexedGetter1(ref)
        val setter = indexedSetter1(ref)
        val read = object : KProperty1.Getter<Cell, String> by getter {
            override fun equals(other: Any?) = other is KProperty.Getter<*> && other.property == ref
            override fun hashCode() = ref.hashCode()
        }
        val write = object : KMutableProperty1.Setter<Cell, String> by setter {
            override fun equals(other: Any?) = other is KMutableProperty.Setter<*> && other.property == ref
            override fun hashCode() = ref.hashCode()
        }
        assertEquals(getter, read)
        assertEquals(setter, write)
        assertEquals(2, hashSetOf<KCallable<*>>(read, write, getter, setter).size)
        assertEquals(2, hashSetOf<KCallable<*>>(getter, setter, read, write).size)
        assertFalse(getter.equals(write))
        assertFalse(setter.equals(read))
        assertFalse(indexedGetter1(Cell::late).equals(read))
        assertFalse(indexedSetter1(Cell::late).equals(write))
        val localOnly = object : KProperty1.Getter<Cell, String> by getter {}
        assertFalse(getter.equals(localOnly))
        assertFalse(localOnly.equals(getter))
    }

    @OptIn(ExperimentalCompanionExtensions::class)
    @Test fun accessorViewsDescribeTheirOwnFunctionAndParameterTypes() {
        val ref = Cell::text
        val setter = indexedSetter1(ref)
        assertEquals(listOf(typeOf<Cell>(), typeOf<String>()), setter.parameters.map { it.type })
        assertEquals(typeOf<Unit>(), setter.returnType)
        assertEquals(KVisibility.PUBLIC, setter.visibility)
        assertEquals(Cell::class, setter.container)
        val getter = indexedGetter1(ref)
        val receiver = getter.parameters.single()
        assertEquals(typeOf<Cell>(), receiver.type)
        assertFalse(receiver.isOptional)
        assertFalse(receiver.isVararg)
        assertEquals(typeOf<String>(), getter.returnType)
        assertEquals(KVisibility.PUBLIC, getter.visibility)
        assertEquals(Cell::class, getter.container)
        assertNull(getter.companionExtensionClass)
        assertFalse(getter.isInfix)
        assertFalse(getter.isOperator)
        assertFalse(getter.isSuspend)
        assertTrue(getter.typeParameters.isEmpty())
    }

    @Test fun accessorsExposeModalityAndImplementationFlagsIndependently() {
        val reference = Cell::text
        for (flags in listOf(FUNCTION_FINAL or FUNCTION_INLINE, FUNCTION_OPEN or FUNCTION_EXTERNAL,
            FUNCTION_ABSTRACT)) {
            val table = buildMetadata { property(reference, FUNCTION_PUBLIC or flags) }
            val getter = readMember(reference, table.functions.getValue(reference))
            assertEquals(flags and FUNCTION_FINAL != 0, getter.isFinal)
            assertEquals(flags and FUNCTION_ABSTRACT != 0, getter.isAbstract)
            assertEquals(flags and FUNCTION_OPEN != 0, getter.isOpen)
            assertEquals(flags and FUNCTION_INLINE != 0, getter.isInline)
            assertEquals(flags and FUNCTION_EXTERNAL != 0, getter.isExternal)
        }
    }

    @Test fun distinctHandlesAgreeOnDeclarationWithoutSharingPrivateAccess() {
        val owner = Cell("outside")
        val read = table.expose(Cell.reader)
        val alias = table.expose(Cell.reader)
        assertTrue(hasAccessGrant(read))
        assertFalse(hasAccessGrant(Cell.reader))
        assertSame(Cell.reader, declarationReference(Cell.reader))
        assertFalse(read.equals(owner))
        assertEquals(read, alias)
        assertTrue(read.equals(Cell.reader))
        assertEquals(Cell.reader.hashCode(), read.hashCode())
        assertEquals(Cell::class, declarationOwner(read))
        assertEquals(Cell::class, declarationOwner(Cell.reader))
        assertNull(declarationOwner(::versionLabel))
        setIndexedAccessible(read, true)
        assertEquals("hidden", read.call(owner))
        assertFailsWith<IllegalAccessException> { alias.call(owner) }

        fun property() = assertIs<KMutableProperty1<Cell, String>>(table.expose(Cell.hidden))
        val checked = property()
        val other = property()
        assertEquals(checked, other)
        assertTrue(checked.equals(Cell.hidden))
        assertFalse(checked.equals(read))
        assertEquals(Cell.hidden.hashCode(), checked.hashCode())
        assertSame(Cell.hidden, declarationReference(checked))
        assertFalse(checked.isConst)
        assertFalse(checked.isLateinit)
        val getter = indexedGetter1(checked)
        val setter = indexedSetter1(checked)
        val source = table.functions.getValue(Cell.hidden)
        val write = table.setters.getValue(Cell.hidden)
        assertSame(source, declarationOf(assertNotNull(checked.lookup())))
        assertSame(write, declarationOf(assertNotNull(checked.lookup(setter = true))))
        assertSame(write.parameters, setter.parameters)
        assertNotEquals(source.parameters, getter.parameters)
        assertNull(checked.getDelegate(owner))
        assertFailsWith<IllegalAccessException> { checked(owner) }
        setIndexedAccessible(getter, true)
        assertEquals("hidden", checked.get(owner))
        assertEquals("hidden", checked(owner))
        assertEquals("hidden", checked.call(owner))
        assertEquals("hidden", checked.callBy(mapOf(checked.parameters.single() to owner)))
        assertFailsWith<IllegalAccessException> { other(owner) }
        assertFailsWith<IllegalAccessException> { setter(owner, "forbidden") }
        setIndexedAccessible(setter, true)
        checked.set(owner, "updated")
        assertEquals("updated", getter(owner))
        setIndexedAccessible(getter, false)
        assertFailsWith<IllegalAccessException> { checked.get(owner) }
        setter.call(owner, "writer still enabled")
        assertEquals("writer still enabled", read.call(owner))
    }

    @Test fun privateSetterProtectsAnOtherwisePublicProperty() {
        val owner = Cell("public").also { it.late = "before" }
        val checked = assertIs<KMutableProperty1<Cell, String>>(table.expose(Cell::late))
        assertTrue(checked.isLateinit)
        assertTrue(indexedIsLateinit(checked))
        assertTrue(indexedIsLateinit(Cell::late))
        assertFalse(indexedIsLateinit(Cell::text))
        assertTrue(indexedIsConst(::versionLabel))
        assertFalse(indexedIsConst(Cell::text))
        assertEquals("before", checked.get(owner))
        assertFailsWith<IllegalAccessException> { checked.set(owner, "after") }
        setIndexedAccessible(checked.setter, true)
        checked.set(owner, "after")
        assertEquals("after", checked.get(owner))
        val plain = Cell::text
        assertSame(plain, table.expose(plain))
        val missing = Cell::size
        assertSame(missing, table.expose(missing))
    }

    @Test fun rawPrivateReferenceAndItsCheckedFunctionShareOnlyTheirOwnGrant() {
        val first = readInFreshScope()
        setIndexedAccessible(first, true)
        try {
            // A previous run may have left its canonical reader open. The next one must start independently.
            val second = readInFreshScope()
            assertNotSame(first, second)
            assertFalse(indexedAccessible(second))
            assertTrue(indexedAccessible(first))
        } finally {
            setIndexedAccessible(first, false)
        }
    }

    private fun readInFreshScope(): KFunction<*> {
        val probe = PrivateRead::class.java
        val loader = ScopeClasses(javaClass.classLoader, probe.name, ContractProvider::class.java.name,
            Cell::class.java.name, Decorated::class.java.name, Label::class.java.name, javaClass.name + "Kt")
        val run = loader.loadClass(probe.name).getDeclaredConstructor().newInstance() as Callable<*>
        return assertIs<KFunction<*>>(run.call())
    }

    class PrivateRead : Callable<KFunction<*>> {
        override fun call(): KFunction<*> {
            val table = assertNotNull(indexedEntry(Cell::class)).details
            val owner = Cell("owner")
            val raw = Cell.reader
            val checked = indexedFunction(raw)
            assertFailsWith<IllegalAccessException> { checked.call(owner) }
            setIndexedAccessible(raw, true)
            try {
                assertEquals("hidden", checked.call(owner))
                assertFailsWith<IllegalAccessException> { table.expose(raw).call(owner) }
            } finally {
                setIndexedAccessible(raw, false)
            }
            assertFailsWith<IllegalAccessException> { checked.call(owner) }
            val cached = assertIs<KProperty1<Cell, *>>(table.expose(Cell::cached))
            setIndexedAccessible(cached, true)
            assertSame(owner.storage, indexedDelegate(cached, owner))
            assertFailsWith<IllegalAccessException> { indexedDelegate(Cell::cached, owner) }
            return raw
        }
    }

    @Test fun methodGetterAndFieldSetterObserveTheirOwnGrantBits() {
        val details = buildMetadata {
            property(Cell.hidden, FUNCTION_PRIVATE or FUNCTION_FIELD or FUNCTION_GETTER_METHOD, FUNCTION_PRIVATE)
        }
        val ref = assertIs<KMutableProperty1<Cell, String>>(details.expose(Cell.hidden))
        val owner = Cell("initial")
        val getter = ref.getter
        val setter = ref.setter
        setIndexedAccessible(getter, true)
        setter.call(owner, "first")
        setIndexedAccessible(setter, false)
        assertEquals("first", getter.call(owner))
        assertFailsWith<IllegalAccessException> { setter.call(owner, "denied") }
        setIndexedAccessible(getter, false)
        setIndexedAccessible(setter, true)
        setter.call(owner, "second")
        assertFailsWith<IllegalAccessException> { getter.call(owner) }
    }

    @Test fun setterOnlyOpensTheGetterWhenBothUseTheSameBackingField() {
        val owner = Cell("initial")
        for (shape in listOf(FUNCTION_FIELD, FUNCTION_ACCESS_MASK)) {
            val details = buildMetadata { property(Cell.hidden, FUNCTION_PRIVATE or shape, FUNCTION_PRIVATE) }
            val ref = assertIs<KMutableProperty1<Cell, String>>(details.expose(Cell.hidden))
            setIndexedAccessible(ref.setter, true)
            ref.set(owner, "changed")
            assertEquals(shape == FUNCTION_FIELD, indexedAccessible(ref.getter))
            if (shape == FUNCTION_FIELD) assertEquals("changed", ref.get(owner))
            else assertFailsWith<IllegalAccessException> { ref.get(owner) }
        }
        val details = buildMetadata {
            add(::versionLabel, typeOf<() -> String>(), FUNCTION_PRIVATE or FUNCTION_CONST, emptyList()) { versionLabel }
        }
        assertTrue(assertIs<KProperty<*>>(details.expose(::versionLabel)).isConst)
    }

    @OptIn(ExperimentalCompanionExtensions::class)
    @Test fun foreignPropertiesSupplyTheirOwnAccessorsAndMissingAnnotationMetadata() {
        val raw = Cell::text
        val one = object : KMutableProperty1<Cell, String> by raw {
            override val getter = indexedGetter1(raw)
            override val setter = indexedSetter1(raw)
            override val annotations = listOf(Label("parent"))
        }
        val bound = Cell("before")::text
        val zero = object : KMutableProperty0<String> by bound {
            override val getter = indexedGetter0(bound)
            override val setter = indexedSetter0(bound)
        }
        val extension = assertIs<KMutableProperty2<Cell, String, String>>(Decorated)
        val two = object : KMutableProperty2<Cell, String, String> by extension {
            override val getter = indexedGetter2(extension)
            override val setter = indexedSetter2(extension)
        }
        for (ref in listOf<KMutableProperty<*>>(zero, one, two)) {
            assertSame(ref.getter, indexedGetter(ref))
            assertSame(ref.setter, indexedSetter(ref))
        }
        val details = buildMetadata {
            add(one, typeOf<(Cell) -> String>(), FUNCTION_PRIVATE, null) { one.get(it[0] as Cell) }
            getterAnnotations(null)
            plainParameter(null, PARAMETER_INSTANCE)
            add(one, typeOf<(Cell, String) -> Unit>(), FUNCTION_SETTER, null) { one.set(it[0] as Cell, it[1] as String) }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("value", PARAMETER_VALUE)
        }
        val checked = assertIs<KMutableProperty1<Cell, String>>(details.expose(one))
        assertEquals(listOf<Annotation>(Label("parent")), checked.annotations)
        assertEquals(listOf<Annotation>(Label("getter")), checked.getter.annotations)
        assertEquals(listOf<Annotation>(Label("setter")), checked.setter.annotations)
        val foreign = object : KFunction<String> by Cell.reader {
            override val annotations = listOf(Label("foreign"))
            override val isOperator = true
            override val isInfix = true
            override val isSuspend = true
            override val companionExtensionClass = Cell::class
        }
        val getter = readMember(raw, foreign)
        assertEquals(listOf<Annotation>(Label("foreign")), getter.annotations)
        assertTrue(getter.isOperator)
        assertTrue(getter.isInfix)
        assertTrue(getter.isSuspend)
        assertEquals(Cell::class, getter.companionExtensionClass)
    }

    @OptIn(ExperimentalContextParameters::class)
    @Test fun contextPropertyKeepsGeneralAccessorsWithExplicitContextSlots() {
        val owner = Cell("before")
        val metadata = buildMetadata {
            property(Cell::text, slot = PARAMETER_CONTEXT)
            add(Cell::size, typeOf<(Cell) -> Int>(), FUNCTION_PUBLIC, emptyList()) { (it[0] as Cell).size }
            plainParameter(null, PARAMETER_CONTEXT)
        }
        val mutable = assertIs<KMutableProperty<*>>(metadata.expose(Cell::text))
        val readOnly = assertIs<KProperty<*>>(metadata.expose(Cell::size))
        assertFalse(mutable is KMutableProperty1<*, *>)
        assertFalse(readOnly is KMutableProperty<*>)
        assertFalse(readOnly is KProperty1<*, *>)
        assertEquals(KParameter.Kind.CONTEXT, readOnly.parameters.single().kind)
        assertEquals(KParameter.Kind.CONTEXT, readOnly.getter.parameters.single().kind)
        val getter = indexedGetter(mutable)
        val setter = indexedSetter(mutable)
        assertEquals("before", getter.call(owner))
        setter.call(owner, "after")
        assertEquals("after", mutable.call(owner))
        assertEquals(5, indexedGetter(readOnly).call(owner))
    }

    @Test fun unindexedDelegatesAndPropertyFlagsStayWithTheOriginalImplementation() {
        val token = Any()
        val reference = object : PropertyReference1Impl(Cell::class.java, "other", "other()I", 0) {
            override fun getDelegate(receiver: Any?) = token
            override val isConst get() = true
            override val isLateinit get() = false
        }
        val wrapper = object : KProperty1<Any?, Any?> by reference {}
        for (ref in listOf<KProperty1<Any?, Any?>>(reference, wrapper)) {
            assertSame(token, indexedDelegate(ref, Cell("a")))
            assertTrue(indexedIsConst(ref))
            assertFalse(indexedIsLateinit(ref))
        }
    }
}
