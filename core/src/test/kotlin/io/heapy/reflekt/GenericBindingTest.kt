package io.heapy.reflekt

import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.model.*
import kotlin.jvm.internal.TypeReference
import kotlin.reflect.*
import kotlin.test.*

class GenericBindingTest {
    private class Target<T, U> {
        fun copy(left: T, right: U? = null) = left to right
        fun collect(vararg values: String) = values.size
    }

    private fun HeaderClasses.named(varargSlot: Boolean, jvm: Boolean): GeneratedFunction {
        val key = if (varargSlot) Target<String, String>::collect else Target<String, String>::copy
        val builder = MetadataBuilder(jvm)
        with(builder) {
            declare(Target::class, "T", KVariance.INVARIANT)
            declare(Target::class, "U", KVariance.INVARIANT)
            declare(key, "M", KVariance.INVARIANT)
            fun token(kind: KClass<*>) = classType(loadClass(kind.java.name).kotlin, false, false)
            bounds(0, token(HeaderCases.Left::class))
            bounds(1, token(HeaderCases.Right::class))
            bounds(2, classType(child, false, false))
            val receiver = typeOf<Target<*, *>>()
            val signature = if (varargSlot) typeOf<(Target<*, *>, Array<String>) -> Int>() else
                TypeReference(Function3::class,
                    listOf(receiver, parameterType(0, false), parameterType(1, true), typeOf<Any?>())
                        .map(KTypeProjection::invariant), false)
            add(key, signature, FUNCTION_PUBLIC, emptyList()) { reads += "invoke"; 42 }
            plainParameter(null, PARAMETER_INSTANCE)
            if (varargSlot) plainParameter("values", PARAMETER_VALUE or PARAMETER_VARARG)
            else {
                plainParameter("left", PARAMETER_VALUE)
                plainParameter("right", PARAMETER_VALUE or PARAMETER_OPTIONAL)
            }
        }
        return builder.build().functions.getValue(key)
    }

    @Test fun defaultPlaceholdersResolveInParameterOrderBeforeTheFirstMapCallback() {
        for (jvm in listOf(false, true)) for (varargSlot in listOf(false, true)) {
            val classes = HeaderClasses()
            val function = classes.named(varargSlot, jvm)
            val bound = BoundFunction(function, Target<String, String>())
            val input = bound.parameters
            assertEquals(input.indices.toList(), input.map(KParameter::index))
            assertTrue(classes.reads.isEmpty())
            val entries = if (varargSlot) emptyMap() else mapOf(input.first() to "value")
            val args = object : Map<KParameter, Any?> by entries {
                override fun containsKey(key: KParameter): Boolean {
                    classes.reads += "key${key.index}"
                    return entries.containsKey(key)
                }
            }
            assertEquals(42, bound.callBy(args))
            val caller = when {
                jvm -> emptyList()
                varargSlot -> listOf("child", "base")
                else -> listOf("child", "base", "right", "left")
            }
            assertEquals(caller + input.indices.map { "key$it" } + "invoke", classes.reads)
        }
    }
}
