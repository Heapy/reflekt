package io.heapy.reflekt

import io.heapy.reflekt.access.hasAccessGrant
import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import io.heapy.reflekt.model.ClassOperation.*
import io.heapy.reflekt.resolution.*
import io.heapy.reflekt.selection.MemberResolver
import kotlin.reflect.*
import kotlin.test.*

class SelectionContractTest {
    private annotation class Route
    private class Resource(val count: Int) {
        constructor(text: String) : this(text.length)
        val label get() = "#$count"
        val context get() = count
        val extension get() = count
        fun render() = label
        fun inherited() = count
        fun append(value: String) = label + value
        companion object {
            val version get() = "v1"
            fun empty() = Resource(0)
        }
    }

    private val byCount: KFunction1<Int, Resource> = ::Resource
    private val byName: KFunction1<String, Resource> = ::Resource

    private fun entry(initialize: MetadataBuilder.() -> Unit) =
        TypeEntry(Resource::class, emptyList(), emptyList(), null, ClassModifiers(0), null, initialize)

    private fun MetadataBuilder.countConstructor(flags: Int = 0) {
        add(byCount, typeOf<(Int) -> Resource>(), FUNCTION_CONSTRUCTOR or flags, emptyList()) { Resource(it[0] as Int) }
        plainParameter("count", PARAMETER_VALUE)
    }

    @Test fun incompleteAndPrivateAndOverloadedConstructorsNeverBypassEnumeration() {
        val partial = entry { countConstructor() }
        assertNull(partial.uniqueConstructor(invoke = false))
        assertNull(partial.matchingConstructors { _, _ -> error("The selection is incomplete") })
        val privateOnly = entry { countConstructor(FUNCTION_PRIVATE); complete(COMPLETE_CONSTRUCTORS) }
        assertNull(privateOnly.uniqueConstructor(invoke = true))
        assertEquals(emptyList(), privateOnly.matchingConstructors { _, _ -> error("Private constructor") })

        val public = entry {
            countConstructor()
            add(Resource::render, typeOf<(Resource) -> String>(), FUNCTION_DECLARED, emptyList()) { error("Member") }
            plainParameter(null, PARAMETER_INSTANCE)
            complete(COMPLETE_CONSTRUCTORS)
        }
        assertEquals(listOf(byCount), public.resolve(CONSTRUCTORS))
        assertSame(byCount, public.uniqueConstructor(invoke = false))
        val target = assertNotNull(public.uniqueConstructor(invoke = true))
        assertNotSame<KFunction<*>>(byCount, target)
        assertEquals(7, assertIs<Resource>(target.call(7)).count)
        assertFailsWith<IllegalArgumentException> { public.resolve(CREATE_INSTANCE) }
        assertEquals(listOf<KFunction<*>>(byCount), public.matchingConstructors { _, signature ->
            signature == typeOf<(Int) -> Resource>()
        })
        assertEquals(emptyList(), public.matchingConstructors { _, _ -> false })

        val overloaded = entry {
            countConstructor()
            add(byName, typeOf<(String) -> Resource>(), FUNCTION_CONSTRUCTOR, emptyList()) { Resource(it[0] as String) }
            plainParameter("text", PARAMETER_VALUE)
            complete(COMPLETE_CONSTRUCTORS)
        }
        assertNull(overloaded.uniqueConstructor(invoke = false))
        assertEquals(listOf<KFunction<*>>(byName), overloaded.matchingConstructors { ref, _ -> ref == byName })
    }

    private fun members() = buildMetadata {
        countConstructor()
        add(Resource::render, typeOf<(Resource) -> String>(), FUNCTION_DECLARED or FUNCTION_PRIVATE, listOf(Route())) {
            (it[0] as Resource).render()
        }
        annotationType(Route::class, "api.Endpoint\napi.Binding")
        plainParameter(null, PARAMETER_INSTANCE)
        add(Resource::inherited, typeOf<(Resource) -> Int>(), FUNCTION_PUBLIC, emptyList()) {
            (it[0] as Resource).inherited()
        }
        plainParameter(null, PARAMETER_INSTANCE)
        add(Resource::append, typeOf<(Resource, String) -> String>(), FUNCTION_DECLARED or FUNCTION_EXTENSION, emptyList()) {
            (it[0] as Resource).append(it[1] as String)
        }
        plainParameter(null, PARAMETER_INSTANCE)
        plainParameter(null, PARAMETER_EXTENSION)
        add(Resource.Companion::empty, typeOf<() -> Resource>(), FUNCTION_STATIC or FUNCTION_DECLARED, emptyList()) {
            Resource.empty()
        }
        add(Resource::label, typeOf<(Resource) -> String>(), FUNCTION_DECLARED, emptyList()) { (it[0] as Resource).label }
        plainParameter(null, PARAMETER_INSTANCE)
        add(Resource::extension, typeOf<(Resource, String) -> Int>(), FUNCTION_EXTENSION, emptyList()) {
            (it[0] as Resource).extension
        }
        plainParameter(null, PARAMETER_INSTANCE)
        plainParameter(null, PARAMETER_EXTENSION)
        add(Resource::context, typeOf<(Resource) -> Int>(), FUNCTION_DECLARED, emptyList()) { (it[0] as Resource).context }
        plainParameter("resource", PARAMETER_CONTEXT)
        add(Resource.Companion::version, typeOf<() -> String>(), FUNCTION_STATIC, emptyList()) { Resource.version }
        complete(COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES or COMPLETE_STATICS)
    }

    @Test fun memberQueriesDistinguishStaticsExtensionsContextsAndInheritedDeclarations() {
        val metadata = members()
        val resolver = MemberResolver(metadata, fallback = false)
        val expected = mapOf(
            MEMBERS to "render inherited append empty label extension context version",
            DECLARED_MEMBERS to "render append empty label context",
            FUNCTIONS to "render inherited append empty",
            DECLARED_FUNCTIONS to "render append empty",
            MEMBER_FUNCTIONS to "render inherited",
            DECLARED_MEMBER_FUNCTIONS to "render",
            MEMBER_EXTENSION_FUNCTIONS to "append",
            DECLARED_MEMBER_EXTENSION_FUNCTIONS to "append",
            MEMBER_PROPERTIES to "label",
            DECLARED_MEMBER_PROPERTIES to "label",
            MEMBER_EXTENSION_PROPERTIES to "extension",
            DECLARED_MEMBER_EXTENSION_PROPERTIES to "",
            STATIC_FUNCTIONS to "empty",
            STATIC_PROPERTIES to "version",
        )
        for ((operation, names) in expected) {
            val items = assertNotNull(resolver.select(operation))
            assertEquals(names, items.joinToString(" ") { it.name }, operation.name)
        }
        val partial = MemberResolver(buildMetadata { complete(COMPLETE_FUNCTIONS) }, fallback = false)
        assertNull(partial.select(STATIC_PROPERTIES))
        assertNull(partial.select(MEMBERS))
        assertEquals(emptyList(), partial.select(MEMBER_FUNCTIONS))
        val inheritedFallback = MemberResolver(metadata, fallback = true)
        assertNull(inheritedFallback.select(MEMBERS))
        assertEquals("render", inheritedFallback.select(DECLARED_MEMBER_FUNCTIONS)?.single()?.name)
    }

    @Test fun declarationFilteringRetainsAnnotationNamesThroughARestrictedView() {
        val metadata = members()
        val matches = metadata.declaredCallables().toList()
        assertEquals(listOf("render", "append", "label", "context"), matches.map { it.name })
        assertTrue(hasAccessGrant(matches.first()))
        assertEquals(listOf("api.Endpoint", "api.Binding"), metadata.annotationTypesOf(matches.first())?.get(Route::class))
        assertNull(metadata.annotationTypesOf(matches[1]))
        assertNull(buildMetadata {}.annotationTypesOf(matches.first()))
    }

    @Test fun aContextSlotOnAFunctionDoesNotTurnItIntoAContextProperty() {
        val method = Resource::append
        val metadata = buildMetadata {
            addPlain(method, FUNCTION_PUBLIC or FUNCTION_DECLARED,
                typeOf<String>(), typeOf<Resource>(), typeOf<String>()) { method(it[0] as Resource, it[1] as String) }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("suffix", PARAMETER_CONTEXT)
            complete(COMPLETE_FUNCTIONS)
        }
        val selected = MemberResolver(metadata, fallback = false).select(MEMBER_FUNCTIONS)
        assertSame<KCallable<*>>(method, assertNotNull(selected).single())
        assertEquals("#2!", metadata.functions.getValue(method).call(Resource(2), "!"))
    }
}
