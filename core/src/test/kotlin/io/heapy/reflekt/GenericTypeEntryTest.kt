package io.heapy.reflekt

import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.index.indexedLookup
import io.heapy.reflekt.index.lookup
import io.heapy.reflekt.invocation.BoundFunction
import io.heapy.reflekt.invocation.InvocationView
import io.heapy.reflekt.invocation.SharedFunction
import io.heapy.reflekt.invocation.sharedFunctionReference
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.indexedAccessible
import io.heapy.reflekt.resolution.indexedCallable
import io.heapy.reflekt.resolution.setIndexedAccessible
import io.heapy.reflekt.types.graph.TypeLookup
import io.heapy.reflekt.types.graph.allSupertypes
import java.net.URLClassLoader
import kotlin.jvm.internal.CallableReference
import kotlin.reflect.*
import kotlin.test.*

class GenericTypeEntryTest {
    private class Label<T : CharSequence> private constructor(val text: T) {
        companion object {
            fun <T : CharSequence> create(text: T) = Label(text)
        }
    }

    private fun constructorEntry(onBuild: (MetadataBuilder) -> Unit = {}): Pair<TypeEntry, SharedFunction> {
        val key = assertIs<SharedFunction>(sharedFunctionReference(
            Label::class, "<init>", "<init>(Ljava/lang/CharSequence;)V", 1,
        ))
        val entry = TypeEntry(Label::class, emptyList(), emptyList(), null, 0, null) { builder ->
            onBuild(builder)
            builder.declare(Label::class, "T", KVariance.INVARIANT)
            builder.bounds(0, typeOf<CharSequence>())
            val input = builder.parameterType(0, false)
            val result = builder.classType(Label::class, false, false, KTypeProjection.invariant(input))
            builder.addPlain(key, FUNCTION_CONSTRUCTOR or FUNCTION_PRIMARY or FUNCTION_PRIVATE, result, input, null) {
                Label.create(it.single() as CharSequence)
            }
            builder.plainParameter("text", PARAMETER_VALUE)
            builder.complete(COMPLETE_CONSTRUCTORS)
        }
        return entry to key
    }

    @Test fun privateConstructorViewsShareFrozenTypeParametersAndKeepIndependentGrants() {
        lateinit var retained: MetadataBuilder
        val (entry) = constructorEntry { retained = it }
        val primary = assertIs<KFunction<*>>(entry.constructors.primary())
        val all = assertIs<List<*>>(entry.constructors.all())
        val second = assertIs<KFunction<*>>(all.single())
        assertSame(entry.details, entry.constructorDetails)
        val parameter = assertNotNull(entry.details.typeParameters).single()
        assertEquals("T", parameter.name)
        assertEquals(listOf(typeOf<CharSequence>()), parameter.upperBounds)
        for (fn in listOf(primary, second)) {
            assertFalse(fn.isSuspend)
            assertSame(parameter, fn.typeParameters.singleOrNull())
            assertSame(parameter, fn.parameters.single().type.classifier)
            assertSame(parameter, fn.returnType.arguments.single().type?.classifier)
            assertFailsWith<IllegalAccessException> { fn.call("closed") }
        }
        setIndexedAccessible(primary, true)
        val argument = primary.parameters.single()
        assertEquals("ok", assertIs<Label<*>>(primary.callBy(mapOf(argument to "ok"))).text)
        assertFalse(indexedAccessible(second))
        assertFailsWith<IllegalAccessException> { second.call("closed") }
        // A provider retaining the builder cannot alter either published parameter list.
        retained.declare(Label::class, "Later", KVariance.OUT)
        assertEquals(listOf(parameter), entry.details.typeParameters)
        assertSame(parameter, primary.typeParameters.single())
    }

    @Test fun aLateConstructorLookupCannotReplaceTheFirstPublishedGrant() {
        val (entry, key) = constructorEntry()
        // Two lookups have read the same declaration before either publishes a checked view.
        val late = assertIs<InvocationView>(entry.constructors.primary())
        val first = indexedCallable(key)
        setIndexedAccessible(first, true)
        assertSame(first, key.protect(late))
        assertSame(first, indexedCallable(key))
        assertFalse(indexedAccessible(late))
        assertEquals("bound", assertIs<Label<*>>(key("bound")).text)
        setIndexedAccessible(first, false)
        assertFailsWith<IllegalAccessException> { key("closed") }
    }

    private interface Payload<T>
    private interface Rows<T : CharSequence> : Payload<Array<T>>

    @Test fun eachTraversalRebindsTheArrayComponentOfAnInheritedGenericType() {
        val rows = buildMetadata {
            declare(Rows::class, "T", KVariance.INVARIANT)
            bounds(0, typeOf<CharSequence>())
            val input = KTypeProjection.invariant(parameterType(0, false))
            val array = classType(Array<CharSequence>::class, false, false, input)
            supertypes(listOf(classType(Payload::class, false, false, KTypeProjection.invariant(array))))
        }
        val payload = buildMetadata {
            declare(Payload::class, "T", KVariance.INVARIANT)
            supertypes(listOf(typeOf<Any>()))
        }
        val graph: TypeLookup = mapOf(Rows::class to rows, Payload::class to payload)::get

        fun verify(parent: KType, projected: KType, component: Class<*>) {
            val child = buildMetadata { supertypes(listOf(parent)) }
            val path = assertNotNull(with(graph) { allSupertypes(child) })
            assertEquals(listOf(parent, projected, typeOf<Any>()), path)
            val array = assertNotNull(path[1].arguments.single().type)
            assertEquals(component, assertIs<KClass<*>>(array.classifier).java.componentType)
        }

        verify(typeOf<Rows<String>>(), typeOf<Payload<Array<String>>>(), String::class.java)
        verify(typeOf<Rows<*>>(), typeOf<Payload<Array<*>>>(), Any::class.java)
        verify(typeOf<Rows<StringBuilder>>(), typeOf<Payload<Array<StringBuilder>>>(), StringBuilder::class.java)
    }

    @Test fun missingParentParametersDoNotEraseAnInheritedArrayType() {
        val child = buildMetadata { supertypes(listOf(typeOf<Rows<String>>())) }
        val parent = buildMetadata {
            allSupertypes(listOf(listOf(typeOf<Payload<Array<CharSequence>>>(), typeOf<Any>())))
        }
        val incomplete: TypeLookup = mapOf(Rows::class to parent)::get
        assertNull(with(incomplete) { allSupertypes(child) })
    }

    private class Message {
        fun render(prefix: String, value: Int) = prefix + value
    }

    @Test fun bindingOnlyContextsRenumbersTheRemainingValueAfterTheUnboundReceiver() {
        val entry = TypeEntry(Message::class, emptyList(), emptyList(), null, 0, null) { builder ->
            builder.add(Message::render, typeOf<(Message, String, Int) -> String>(), FUNCTION_PUBLIC, emptyList()) { args ->
                (args[0] as Message).render(args[1] as String, args[2] as Int)
            }
            builder.plainParameter(null, PARAMETER_INSTANCE)
            builder.plainParameter("prefix", PARAMETER_CONTEXT)
            builder.plainParameter("value", PARAMETER_VALUE)
        }
        val source = entry.details.functions.getValue(Message::render)
        val view = BoundFunction(source, CallableReference.NO_RECEIVER, arrayOf(">"), identity = source, guard = null)
        val (instance, value) = view.parameters
        assertEquals(listOf(0, 1), view.parameters.map { it.index })
        assertEquals(listOf(KParameter.Kind.INSTANCE, KParameter.Kind.VALUE), view.parameters.map { it.kind })
        assertEquals(listOf(0, 1, 2), source.parameters.map { it.index })
        val message = Message()
        assertEquals(">1", view.call(message, 1))
        assertEquals(">2", view.callBy(mapOf(value to 2, instance to message)))
        assertFailsWith<IllegalArgumentException> { view.callBy(mapOf(value to 3)) }
    }

    @Test fun anUnrelatedContextLoaderCannotHideTheDefiningRegistry() {
        val thread = Thread.currentThread()
        val previous = thread.contextClassLoader
        val defining = indexedLookup(Label::class.java)
        URLClassLoader(emptyArray(), ClassLoader.getPlatformClassLoader()).use { unrelated ->
            try {
                thread.contextClassLoader = unrelated
                assertSame(defining, lookup)
                assertSame(defining, indexedLookup(Label::class.java))
            } finally {
                thread.contextClassLoader = previous
            }
        }
    }
}
