package io.heapy.reflekt

import io.heapy.reflekt.metadata.*
import io.heapy.reflekt.model.*
import kotlin.jvm.internal.*
import kotlin.reflect.*
import kotlin.test.*

private interface Port {
    fun handle(): String
    val state: String
}
private interface Remote : Port {
    override fun handle(): String = "default"
    override val state get() = "default"
}
private interface AbstractPeer : Port
private class Diamond : AbstractPeer, Remote
private open class Handler {
    open fun handle(): String = "class"
    val state get() = "class"
    fun independent() = "class"
}
private class Active : Port, Handler()

private annotation class Origin(val name: String)

private open class Mapper<T> {
    open fun convert(input: T): T = input
    private fun hidden() = 0
    companion object { fun factory() = Mapper<Any>() }
}
private class ConcreteMapper : Mapper<String>() {
    override fun convert(input: String) = "local:$input"
    fun convert() = "empty"
    fun convert(value: Int) = value
    fun other(value: String) = value
}

class InheritedSelectionTest {
    private val completeMembers = COMPLETE_PROPERTIES or COMPLETE_FUNCTIONS
    private val declared = COMPLETE_DECLARED_PROPERTIES or COMPLETE_DECLARED_FUNCTIONS

    private fun methods(
        type: KType, handle: KCallable<*>, property: KCallable<*>, label: String, flags: Int,
    ) = buildMetadata {
        typeParameters(emptyList())
        val signature = classType(Function1::class, false, false,
            KTypeProjection.invariant(type), KTypeProjection.invariant(typeOf<String>()))
        for (reference in listOf(handle, property)) {
            add(reference, signature, flags or FUNCTION_DECLARED, listOf(Origin(label))) { label }
            plainParameter(null, PARAMETER_INSTANCE)
        }
        complete(completeMembers)
    }

    private fun link(type: KClass<*>, parents: List<KType>, jvm: Boolean): ClassMetadata {
        val tables = mapOf(
            Port::class to methods(typeOf<Port>(), Port::handle, Port::state, "port", FUNCTION_ABSTRACT),
            Handler::class to methods(typeOf<Handler>(), Handler::handle, Handler::state, "class", FUNCTION_OPEN),
            Remote::class to methods(typeOf<Remote>(), Remote::handle, Remote::state, "remote", FUNCTION_OPEN),
            AbstractPeer::class to methods(typeOf<AbstractPeer>(), AbstractPeer::handle, AbstractPeer::state,
                "peer", FUNCTION_ABSTRACT),
        )
        val builder = MetadataBuilder()
        builder.supertypes(parents)
        builder.complete(declared)
        val flags = CLASS_LINK_MEMBERS or if (jvm) CLASS_JVM_MEMBER_DISPATCH else 0
        return builder.buildFor(type, linkingClass(flags), tables::get)
    }

    @Test fun anInterfaceDiamondKeepsTheFirstDeclarationsIdentity() {
        for (jvm in listOf(false, true)) {
            for (reverse in listOf(false, true)) {
                val edges = listOf(typeOf<AbstractPeer>(), typeOf<Remote>())
                val result = link(Diamond::class, if (reverse) edges.reversed() else edges, jvm)
                assertTrue(result.knowsMembers)
                assertEquals(2, result.functions.size)
                for (method in result.functions.values) {
                    val expected = if (reverse) "remote" else "peer"
                    assertEquals(listOf(Origin(expected)), method.annotations)
                    assertEquals(expected, method.call(Diamond()))
                    assertEquals(!reverse && jvm, method.isAbstract)
                    assertEquals(!method.isAbstract, method.isOpen)
                }
            }
            val both = link(Diamond::class, listOf(typeOf<Port>(), typeOf<AbstractPeer>()), jvm)
            assertTrue(both.functions.values.all { it.isAbstract && !it.isOpen })
        }
    }

    @Test fun classMethodsAndPropertiesHaveDifferentDiamondPrecedence() {
        for (jvm in listOf(false, true)) {
            val edges = listOf(typeOf<Port>(), typeOf<Handler>())
            val current = link(Active::class, edges, jvm)
            val method = current.functions.getValue(Active::handle)
            assertFalse(method.isAbstract)
            assertTrue(method.isOpen)
            assertEquals(listOf(Origin(if (jvm) "class" else "port")), method.annotations)
            val property = current.functions.getValue(Active::state)
            assertEquals(listOf(Origin("port")), property.annotations)
            assertEquals(jvm, property.isAbstract)
            val reversed = link(Active::class, edges.reversed(), jvm)
            assertEquals(2, reversed.functions.size)
            assertTrue(reversed.functions.values.all { it.annotations == listOf(Origin("class")) && it.isOpen })
        }
    }

    @Test fun missingParentPreservesOnlySharedSlotsRegardlessOfParentOrder() {
        for (reverse in listOf(false, true)) {
            val edges = listOf(typeOf<Port>(), typeOf<Handler>())
            val parent = buildMetadata {
                typeParameters(emptyList())
                for (ref in listOf(Handler::handle, Handler::independent)) {
                    addPlain(ref, FUNCTION_DECLARED, typeOf<String>(), typeOf<Handler>(), null) { "new" }
                    plainParameter(null, PARAMETER_INSTANCE)
                }
                complete(completeMembers)
            }
            val sources = mutableListOf<KClass<*>>()
            val builder = MetadataBuilder().apply {
                complete(declared)
                supertypes(if (reverse) edges.reversed() else edges)
                addPlain(Active::handle, 0, typeOf<String>(), typeOf<Active>(), null) { "merged" }
                inheritedFrom(0, 1)
                plainParameter(null, PARAMETER_INSTANCE)
                addPlain(Active::independent, 0, typeOf<String>(), typeOf<Active>(), null) { "old" }
                plainParameter(null, PARAMETER_INSTANCE)
            }
            val result = builder.buildFor(Active::class, linkingClass(CLASS_LINK_MEMBERS)) {
                sources.add(it)
                if (it == Handler::class) parent else null
            }
            assertEquals(edges.map { it.classifier }.let { if (reverse) it.reversed() else it }, sources)
            assertFalse(result.knowsMembers)
            assertEquals("merged", result.functions.getValue(Active::handle).call(Active()))
            assertEquals("new", result.functions.getValue(Active::independent).call(Active()))
        }
    }

    @Test fun incompleteParentsOnlyFreezeTheMissingCategory() {
        for (incomplete in listOf(COMPLETE_PROPERTIES, COMPLETE_FUNCTIONS)) {
            val contract = buildMetadata {
                typeParameters(emptyList())
                val provided = if (incomplete == COMPLETE_FUNCTIONS) Port::state else Port::handle
                addPlain(provided, FUNCTION_DECLARED or FUNCTION_ABSTRACT, typeOf<String>(), typeOf<Port>(), null) { "contract" }
                plainParameter(null, PARAMETER_INSTANCE)
                complete(completeMembers and incomplete.inv())
            }
            val base = methods(typeOf<Handler>(), Handler::handle, Handler::state, "base", FUNCTION_OPEN)
            val tables = mapOf(Handler::class to base, Port::class to contract)
            for (reverse in listOf(false, true)) {
                val edges = listOf(typeOf<Port>(), typeOf<Handler>())
                val builder = MetadataBuilder().apply {
                    complete(declared)
                    supertypes(if (reverse) edges.reversed() else edges)
                    for (reference in listOf(Active::handle, Active::state)) {
                        addPlain(reference, 0, typeOf<String>(), typeOf<Active>(), null) { "merged" }
                        inheritedFrom(0, 1)
                        plainParameter(null, PARAMETER_INSTANCE)
                    }
                }
                val result = builder.buildFor(Active::class, linkingClass(CLASS_LINK_MEMBERS), tables::get)
                val unverified = if (incomplete == COMPLETE_FUNCTIONS) Active::handle else Active::state
                val verified = if (incomplete == COMPLETE_FUNCTIONS) Active::state else Active::handle
                assertEquals(completeMembers and incomplete.inv(), result.completeness and completeMembers)
                assertEquals("merged", result.functions.getValue(unverified).call(Active()))
                assertEquals(if (reverse) "base" else "contract", result.functions.getValue(verified).call(Active()))
            }
        }
    }

    @Test fun invalidLastEdgeCannotLeaveAnEarlierParentInstalled() {
        val installed = methods(typeOf<Handler>(), Handler::handle, Handler::state, "base", FUNCTION_OPEN)
        for (invalid in listOf(typeOf<String>(), typeOf<Active>())) {
            val builder = MetadataBuilder().apply {
                complete(declared)
                supertypes(listOf(typeOf<Handler>(), invalid))
                addPlain(Active::handle, 0, typeOf<String>(), typeOf<Active>(), null) { "compiled" }
                plainParameter(null, PARAMETER_INSTANCE)
            }
            val result = builder.buildFor(Active::class, linkingClass(CLASS_LINK_MEMBERS)) { installed }
            assertFalse(result.knowsMembers)
            assertEquals("compiled", result.functions.getValue(Active::handle).call(Active()))
            assertFalse(result.functions.containsKey(Active::state))
        }
    }

    private fun parent() = buildMetadata {
        declare(Mapper::class, "T", KVariance.INVARIANT)
        bounds(0, typeOf<Any?>())
        val arg = parameterType(0, false)
        val owner = classType(Mapper::class, false, false, KTypeProjection.invariant(arg))
        addPlain(Mapper<String>::convert, FUNCTION_DECLARED or FUNCTION_OPEN, arg, owner, arg) { it[1] }
        plainParameter(null, PARAMETER_INSTANCE)
        plainParameter("input", PARAMETER_VALUE)
        val constructor: KFunction0<Mapper<String>> = ::Mapper
        addPlain(constructor, FUNCTION_CONSTRUCTOR, owner, null, null) { Mapper<String>() }
        addPlain(Mapper.Companion::factory, FUNCTION_STATIC, owner, null, null) { Mapper.factory() }
        val hidden = FunctionReferenceImpl(1, Mapper::class.java, "hidden", "hidden()I", 0)
        addPlain(hidden, FUNCTION_PRIVATE, typeOf<Int>(), owner, null) { 0 }
        complete(completeMembers)
    }

    @Test fun declaredOverrideMatchesByProjectedParametersWithoutDroppingOtherOverloads() {
        val zero: KFunction1<ConcreteMapper, String> = ConcreteMapper::convert
        val int: KFunction2<ConcreteMapper, Int, Int> = ConcreteMapper::convert
        val string: KFunction2<ConcreteMapper, String, String> = ConcreteMapper::convert
        for (includeOverride in listOf(false, true)) for (existing in listOf(false, true)) {
            val owner = typeOf<ConcreteMapper>()
            val builder = MetadataBuilder().apply {
                complete(declared)
                supertypes(listOf(typeOf<Mapper<String>>()))
                addPlain(ConcreteMapper::other, FUNCTION_DECLARED, typeOf<String>(), owner, typeOf<String>()) { it[1] }
                plainParameter(null, PARAMETER_INSTANCE)
                plainParameter("value", PARAMETER_VALUE)
                addPlain(zero, FUNCTION_DECLARED, typeOf<String>(), owner, null) { "empty" }
                plainParameter(null, PARAMETER_INSTANCE)
                addPlain(int, FUNCTION_DECLARED, typeOf<Int>(), owner, typeOf<Int>()) { it[1] }
                plainParameter(null, PARAMETER_INSTANCE)
                plainParameter("value", PARAMETER_VALUE)
                if (existing) {
                    // In the old JAR convert(Any) had the same JVM key as the replacement convert(T).
                    val frozen = FunctionReferenceImpl(2, ConcreteMapper::class.java, "convert",
                        "convert(Ljava/lang/Object;)Ljava/lang/Object;", 0)
                    addPlain(frozen, FUNCTION_OPEN, typeOf<Any>(), owner, typeOf<Any>()) { "frozen" }
                    plainParameter(null, PARAMETER_INSTANCE)
                    plainParameter("input", PARAMETER_VALUE)
                }
                if (includeOverride) {
                    addPlain(string, FUNCTION_DECLARED, typeOf<String>(), owner, typeOf<String>()) { "local:" + it[1] }
                    plainParameter(null, PARAMETER_INSTANCE)
                    plainParameter("input", PARAMETER_VALUE)
                }
            }
            val result = builder.buildFor(ConcreteMapper::class, linkingClass(CLASS_LINK_MEMBERS)) { parent() }
            assertTrue(result.knowsMembers)
            assertEquals(listOf("other", "convert", "convert", "convert"), result.functions.values.map { it.name })
            val method = result.functions.values.single {
                it.name == "convert" && it.parameters.getOrNull(1)?.type == typeOf<String>()
            }
            assertEquals(includeOverride, method.isDeclared)
            assertEquals(if (includeOverride) "local:x" else "x", method.call(ConcreteMapper(), "x"))
        }
    }
}
