package io.heapy.reflekt

import io.heapy.reflekt.invocation.GeneratedFunction
import io.heapy.reflekt.metadata.*
import io.heapy.reflekt.model.*
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.reflect.*
import kotlin.test.*

class BoundProjectionTest {
    @Test fun aStarBindingErasesAnArrayToObjectEvenWhenTheOldVariableHadANarrowBound() {
        val builder = MetadataBuilder()
        builder.declare(Parent::class, "C", KVariance.INVARIANT)
        builder.bounds(0, typeOf<Number>())
        val token = builder.parameterType(0, false)
        val key = assertIs<KTypeParameter>(token.classifier)
        val array = builder.classType(Array<Number>::class, false, false, KTypeProjection.invariant(token))
        val projected = assertNotNull(array.project(mapOf(key to KTypeProjection.STAR), emptyMap()))
        assertEquals(Array<Any>::class.java, assertIs<KClass<*>>(projected.classifier).java)
        assertEquals(listOf(KTypeProjection.STAR), projected.arguments)
    }

    private open class Parent<C>
    private class Child : Parent<Int>()

    // Keep the method table independent of the compiler. T references U before U has bounds.
    private fun parent(recursive: Boolean, multiple: Boolean = false): ClassMetadata = buildMetadata {
        val key = FunctionReferenceImpl(2, Parent::class.java, "run",
            "run(Ljava/lang/Comparable;)Ljava/lang/Comparable;", 0)
        declare(Parent::class, "C", KVariance.INVARIANT)
        declare(key, "T", KVariance.INVARIANT)
        if (!recursive) declare(key, "U", KVariance.INVARIANT)
        val component = parameterType(if (recursive) 1 else 2, true)
        val array = classType(Array<Any?>::class, false, false, KTypeProjection.covariant(component))
        bounds(1, classType(Comparable::class, false, false, KTypeProjection.invariant(array)))
        if (multiple) bounds(2, parameterType(0, false), typeOf<java.io.Serializable>())
        else if (!recursive) bounds(2, parameterType(0, false))
        val first = parameterType(1, false)
        addPlain(key, FUNCTION_DECLARED or FUNCTION_OPEN, first, typeOf<Parent<*>>(), first) { it[1] }
        plainParameter(null, PARAMETER_INSTANCE)
        plainParameter("value", PARAMETER_VALUE)
        complete(COMPLETE_FUNCTIONS)
    }

    @Test fun projectedBoundsCannotBeReplacedThroughAnInheritedParameter() {
        val parent = parent(recursive = false, multiple = true)
        val method = inherited(parent)
        val bounds = method.typeParameters.last().upperBounds
        assertFailsWith<UnsupportedOperationException> { (bounds as MutableList<KType>)[0] = typeOf<String>() }
        assertEquals(listOf(typeOf<Int>(), typeOf<java.io.Serializable>()), method.typeParameters.last().upperBounds)
    }

    private fun inherited(parent: ClassMetadata): GeneratedFunction {
        val child = MetadataBuilder().apply {
            supertypes(listOf(typeOf<Parent<Int>>()))
            complete(COMPLETE_DECLARED_FUNCTIONS)
        }
        val table = child.buildFor(Child::class, linkingClass(CLASS_LINK_MEMBERS), mapOf(Parent::class to parent)::get)
        return table.functions.values.single()
    }

    private fun verify(recursive: Boolean, component: Class<*>) {
        val parent = parent(recursive)
        val fn = inherited(parent)
        val params = fn.typeParameters
        val first = params.first()
        assertSame(first, fn.returnType.classifier)
        assertSame(first, fn.parameters.last().type.classifier)
        val bound = first.upperBounds.single()
        assertEquals(Comparable::class, bound.classifier)
        val array = assertNotNull(bound.arguments.single().type)
        assertEquals(component, assertIs<KClass<*>>(array.classifier).java.componentType)
        val arg = array.arguments.single()
        assertEquals(KVariance.OUT, arg.variance)
        assertSame(params.last(), arg.type?.classifier)
        assertTrue(assertNotNull(arg.type).isMarkedNullable)
        assertNotSame(parent.functions.values.single().typeParameters.last(), params.last())
        if (!recursive) assertEquals(typeOf<Int>(), params.last().upperBounds.single())
    }

    @Test fun projectedComponentFollowsAForwardBoundIntoTheDeclaringClass() = verify(false, Int::class.javaObjectType)
    @Test fun projectedComponentMayReferToTheParameterBeingDeclared() = verify(true, Comparable::class.java)
}
