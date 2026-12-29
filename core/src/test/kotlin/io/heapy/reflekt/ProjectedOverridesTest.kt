package io.heapy.reflekt

import io.heapy.reflekt.metadata.linking.narrowerThan
import io.heapy.reflekt.metadata.linking.overrides
import io.heapy.reflekt.invocation.GeneratedFunction
import io.heapy.reflekt.invocation.sharedFunctionReference
import io.heapy.reflekt.metadata.*
import io.heapy.reflekt.model.*
import kotlin.reflect.*
import kotlin.test.*

class ProjectedOverridesTest {
    private interface Wide {
        fun render(tag: String): CharSequence
        val title: CharSequence
    }
    private interface Narrow : Wide {
        override fun render(tag: String): String
        override val title: String
    }
    private class Combined : Wide, Narrow {
        override fun render(tag: String) = "narrow:$tag"
        override val title = "title"
    }
    private annotation class Origin(val owner: String)

    private fun table(type: KType, render: KFunction<*>, title: KProperty<*>, result: KType, label: String) =
        buildMetadata {
            typeParameters(emptyList())
            val flags = FUNCTION_ABSTRACT or FUNCTION_DECLARED
            add(render, classType(Function2::class, false, false, KTypeProjection.invariant(type),
                KTypeProjection.invariant(typeOf<String>()), KTypeProjection.invariant(result)),
                flags, listOf(Origin(label))) { "$label:${it[1]}" }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("tag", PARAMETER_VALUE)
            addPlain(title, flags, result, type, null) { label }
            plainParameter(null, PARAMETER_INSTANCE)
            annotationType(Origin::class, label)
            complete(COMPLETE_PROPERTIES or COMPLETE_FUNCTIONS)
        }

    @Test fun covariantReturnSelectsOneOverrideAndItsMetadataInEitherEdgeOrder() {
        val declarations = mapOf(
            Wide::class to table(typeOf<Wide>(), Wide::render, Wide::title, typeOf<CharSequence>(), "wide"),
            Narrow::class to table(typeOf<Narrow>(), Narrow::render, Narrow::title, typeOf<String>(), "narrow"),
        )
        val edges = listOf(typeOf<Wide>(), typeOf<Narrow>())
        for (order in listOf(edges, edges.reversed())) {
            val result = MetadataBuilder().apply {
                supertypes(order)
                complete(COMPLETE_DECLARED_FUNCTIONS or COMPLETE_DECLARED_PROPERTIES)
            }.buildFor(Combined::class, linkingClass(CLASS_LINK_MEMBERS), declarations::get)
            assertTrue(result.knowsMembers)
            assertEquals(2, result.functions.size)
            val read = result.functions.getValue(Combined::title)
            val render = result.functions.getValue(Combined::render)
            assertEquals(typeOf<String>(), render.returnType)
            assertEquals(typeOf<String>(), read.returnType)
            assertEquals("narrow:tag", render.call(Combined(), "tag"))
            assertEquals("narrow", read.call(Combined()))
            assertEquals(listOf(Origin("narrow")), render.annotations)
            assertEquals(listOf("narrow"), result.annotationTypes!!.values.single().getValue(Origin::class))
        }
    }

    private interface Generic<T> {
        fun <Element : T, Elements : List<Element>> decode(value: Elements): Element
    }
    private enum class Shape { ORIGINAL, EXTRA_BOUND, DIFFERENT_BOUND, DIFFERENT_INPUT, DIFFERENT_KIND, ONE_PARAMETER }

    @Test fun matchingNamesDoNotCollapsePropertyFunctionAndSuspendShapes() {
        fun method(flags: Int, name: String = "title") = buildMetadata {
            val key = sharedFunctionReference(Wide::class, name, "$name()Ljava/lang/String;", 1)
            addPlain(key, flags, typeOf<String>(), typeOf<Wide>(), null) { "method" }
            plainParameter(null, PARAMETER_INSTANCE)
        }.functions.values.single()
        val property = buildMetadata {
            addPlain(Wide::title, 0, typeOf<String>(), typeOf<Wide>(), null) { "property" }
            plainParameter(null, PARAMETER_INSTANCE)
        }.functions.values.single()
        val regular = method(0)
        for (different in listOf(property, method(FUNCTION_SUSPEND), method(0, "heading"))) {
            assertFalse(regular.overrides(different, emptyList()))
            assertFalse(different.overrides(regular, emptyList()))
        }
        assertTrue(method(FUNCTION_OPEN).overrides(regular, emptyList()))
    }

    @Test fun anObsoleteProjectedReturnDoesNotHideTheInstalledDeclaration() {
        val installed = table(typeOf<Wide>(), Wide::render, Wide::title, typeOf<CharSequence>(), "wide")
        val child = MetadataBuilder().apply {
            supertypes(listOf(typeOf<Wide>()))
            complete(COMPLETE_DECLARED_FUNCTIONS or COMPLETE_DECLARED_PROPERTIES)
            addPlain(Combined::title, 0, typeOf<String>(), typeOf<Combined>(), null) { error("stale property") }
            plainParameter(null, PARAMETER_INSTANCE)
            annotationType(Origin::class, "stale")
        }.buildFor(Combined::class, linkingClass(CLASS_LINK_MEMBERS)) { installed }
        val title = child.functions.values.single { it.name == "title" }
        assertEquals(typeOf<CharSequence>(), title.returnType)
        assertEquals("wide", title.call(Combined()))
        assertEquals(listOf("wide"), child.annotationTypes!!.values.single().getValue(Origin::class))
    }

    private interface Parent<T> {
        fun <V : T> pick(value: V): V
    }
    private interface Child<T> : Parent<T>

    @Test fun parentDiscoveryCannotChangeTheTypeParametersAlreadyUsedToProjectTheReceiver() {
        val child = MetadataBuilder()
        child.declare(Child::class, "T", KVariance.INVARIANT)
        val token = child.parameterType(0, false)
        val parameter = assertIs<KTypeParameter>(token.classifier)
        val parameters = mutableListOf(parameter)
        child.typeParameters(parameters)
        child.supertypes(listOf(child.classType(Parent::class, false, false, KTypeProjection.invariant(token))))
        child.complete(COMPLETE_DECLARED_FUNCTIONS)
        val table = child.buildFor(Child::class, linkingClass(CLASS_LINK_MEMBERS)) {
            parameters.clear()
            buildMetadata {
                declare(Parent::class, "A", KVariance.INVARIANT)
                addAnyMethod(Parent::class, "hashCode", FUNCTION_DECLARED)
                complete(COMPLETE_FUNCTIONS)
            }
        }
        val receiver = table.functions.values.single().parameters.first().type
        assertSame(parameter, receiver.arguments.single().type!!.classifier)
        assertSame(parameter, table.typeParameters!!.single())
    }

    @Test fun linkingAnOpenGenericOwnerSubstitutesEachMethodBoundWithTheChildParameter() {
        val parent = buildMetadata {
            declare(Parent::class, "A", KVariance.INVARIANT)
            bounds(0, typeOf<Any?>())
            val key = sharedFunctionReference(Parent::class, "pick", "pick(Ljava/lang/Object;)Ljava/lang/Object;", 2)
            declare(key, "V", KVariance.INVARIANT)
            val outer = parameterType(0, false)
            bounds(1, outer)
            val input = parameterType(1, false)
            val owner = classType(Parent::class, false, false, KTypeProjection.invariant(outer))
            addPlain(key, FUNCTION_DECLARED, input, owner, input) { it[1] }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("value", PARAMETER_VALUE)
            complete(COMPLETE_FUNCTIONS)
        }
        val child = MetadataBuilder().apply {
            declare(Child::class, "B", KVariance.INVARIANT)
            bounds(0, typeOf<CharSequence>())
            val argument = KTypeProjection.invariant(parameterType(0, false))
            supertypes(listOf(classType(Parent::class, false, false, argument)))
            complete(COMPLETE_DECLARED_FUNCTIONS)
        }.buildFor(Child::class, linkingClass(CLASS_LINK_MEMBERS)) { parent }
        val method = child.functions.values.single()
        assertTrue(child.knowsFunctions)
        val owner = child.typeParameters!!.single()
        val parameter = method.typeParameters.single()
        assertEquals(owner, parameter.upperBounds.single().classifier)
        assertNotEquals(parent.functions.values.single().typeParameters.single(), parameter)
        assertEquals(parameter, method.parameters.last().type.classifier)
        assertEquals(parameter, method.returnType.classifier)
        assertEquals(owner, method.parameters.first().type.arguments.single().type!!.classifier)
    }

    // The projected owner is the same. The source methods declare independent type parameters.
    private fun generic(owner: KType, name: String, shape: Shape): GeneratedFunction {
        val key = sharedFunctionReference(Generic::class, "decode", "decode(Ljava/util/List;)Ljava/lang/Object;", 2)
        return buildMetadata {
            declare(key, name, KVariance.INVARIANT)
            val first = parameterType(0, false)
            when (shape) {
                Shape.EXTRA_BOUND -> bounds(0, owner, typeOf<CharSequence>())
                Shape.DIFFERENT_BOUND -> bounds(0, typeOf<CharSequence>())
                else -> bounds(0, owner)
            }
            val list = classType(List::class, false, false, KTypeProjection.invariant(first))
            val input = if (shape == Shape.ONE_PARAMETER) list else {
                declare(key, name + "s", KVariance.INVARIANT)
                bounds(1, list)
                parameterType(1, false)
            }
            val self = classType(Generic::class, false, false, KTypeProjection.invariant(owner))
            addPlain(key, FUNCTION_DECLARED, first, self, if (shape == Shape.DIFFERENT_INPUT) first else input) {
                error("Only the projected signature is queried")
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("value", if (shape == Shape.DIFFERENT_KIND) PARAMETER_EXTENSION else PARAMETER_VALUE)
        }.functions.getValue(key)
    }

    @Test fun methodParameterRenamingPreservesOwnerBoundsAndReferencesBetweenParameters() {
        val host = MetadataBuilder().apply { declare(Generic::class, "T", KVariance.INVARIANT) }
        val type = host.parameterType(0, false)
        val owner = host.build().typeParameters!!
        val method = generic(type, "Element", Shape.ORIGINAL)
        val renamed = generic(type, "Alias", Shape.ORIGINAL)
        assertTrue(method.overrides(renamed, owner))
        assertTrue(renamed.overrides(method, owner))
        for (shape in Shape.entries - Shape.ORIGINAL) {
            val other = generic(type, "Alias", shape)
            assertFalse(method.overrides(other, owner), shape.name)
            assertFalse(other.overrides(method, owner), shape.name)
        }
    }

    @Test fun onlyAStrictlyMoreSpecificConcreteResultWins(): Unit = with<io.heapy.reflekt.types.graph.TypeLookup, Unit>({ null }) {
        val host = MetadataBuilder().apply { declare(Generic::class, "T", KVariance.INVARIANT) }
        val parameter = generic(host.parameterType(0, false), "Element", Shape.ORIGINAL)
        fun returning(type: KType) = buildMetadata {
            addPlain(Wide::title, FUNCTION_DECLARED, type, typeOf<Wide>(), null) { error("unused") }
            plainParameter(null, PARAMETER_INSTANCE)
        }.functions.getValue(Wide::title)
        val text = returning(typeOf<String>())
        val wide = returning(typeOf<CharSequence>())
        assertTrue(text.narrowerThan(wide))
        assertFalse(wide.narrowerThan(text))
        assertFalse(text.narrowerThan(returning(typeOf<String>())))
        assertFalse(text.narrowerThan(returning(typeOf<Number>())))
        assertTrue(text.narrowerThan(parameter))
        assertFalse(parameter.narrowerThan(text))
        assertFalse(parameter.narrowerThan(parameter))
        val strings = returning(typeOf<List<String>>())
        val values = returning(typeOf<List<Any>>())
        assertTrue(strings.narrowerThan(values))
        assertFalse(values.narrowerThan(strings))
        assertTrue(text.narrowerThan(returning(typeOf<String?>())))
        assertFalse(returning(typeOf<String?>()).narrowerThan(text))
        val bounded = MetadataBuilder().apply {
            declare(Generic::class, "B", KVariance.INVARIANT)
            bounds(0, typeOf<CharSequence>())
        }
        val variable = returning(bounded.parameterType(0, false))
        assertTrue(variable.narrowerThan(wide))
        assertFalse(wide.narrowerThan(variable))
        assertFalse(variable.narrowerThan(variable))
        assertFalse(variable.narrowerThan(text))

        val bottom = returning(kotlin.jvm.internal.Reflection.nothingType(typeOf<Void>()))
        val nullable = returning(kotlin.jvm.internal.Reflection.nothingType(typeOf<Void?>()))
        assertTrue(bottom.narrowerThan(text))
        assertFalse(text.narrowerThan(bottom))
        assertTrue(nullable.narrowerThan(returning(typeOf<String?>())))
        assertFalse(nullable.narrowerThan(text))
        assertFalse(returning(typeOf<Void>()).narrowerThan(text))
    }
}
