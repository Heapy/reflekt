package io.heapy.reflekt.plugin.linkage

import io.heapy.reflekt.plugin.recognition.*
import kotlin.metadata.*
import kotlin.test.*

class RegistryLinkageTest {
    private val string = type("kotlin/String")
    private val variable = variable(0)
    private val any = type("kotlin/Any").apply { isNullable = true }
    private val parameter = type("kotlin/reflect/KParameter")
    private val array = type("kotlin/Array", any).apply { arguments.single().variance = KmVariance.OUT }

    @Test fun newTopLevelOperationsInTheRootPackagesRequireARegistryDecision() {
        for (api in listOf(Surface.KOTLIN, Surface.LITE)) {
            val root = api.namespace
            for (name in listOf("newOperation", "invoke", "toString")) {
                val surface = ApiSurface()
                surface.members(KmPackage().apply { functions += function(name, string) }, root)
                val operation = Signature(root, "", name, Form.FUNCTION, STRING)
                assertEquals(listOf(operation), surface.unregistered(emptySet()))
                assertTrue(surface.unregistered(setOf(operation)).isEmpty())
            }
        }
    }

    @Test fun anInheritedMemberDoesNotMaskANewOverload() {
        val surface = ApiSurface()
        val parent = "kotlin.reflect.KCallable"
        val child = "kotlin.reflect.KFunction"
        val call = Signature(parent, parent, "call", Form.FUNCTION, "*", parameters = listOf(VARARGS))
        val overload = call.copy(container = child, receiver = child, parameters = listOf(STRING))
        for (name in listOf(parent, child)) {
            surface.members(KmClass().apply {
                this.name = name.replace('.', '/')
                typeParameters += generic()
                functions += function("call", variable, array)
                if (name == child) {
                    supertypes += type(parent.replace('.', '/'), variable)
                    functions += function("call", variable, string)
                }
            }, name)
        }
        assertEquals(listOf(overload), surface.unregistered(setOf(call)))
    }

    @OptIn(ExperimentalContextParameters::class)
    @Test fun aHelperMustAcceptTheActualReceiverAndPreserveSuspend() {
        for (api in listOf(Surface.KOTLIN, Surface.LITE)) {
            val op = OperationRegistry.entries.single { it.surface == api && it.signature.name == "callSuspend" }
            val receiverName = op.signature.receiver.replace('.', '/')
            val receiver = type(receiverName, variable)
            val call = function("callSuspend", variable, array).apply {
                receiverParameterType = receiver
                typeParameters += generic()
                isSuspend = true
            }
            fun bridge() = function((op.rule as Rule.Helper).function, variable, receiver, array).apply {
                typeParameters += generic()
                isSuspend = true
            }
            fun issues(helper: KmFunction? = null) = ApiSurface().apply {
                members(KmPackage().apply { functions += call }, op.signature.container)
                if (helper != null) members(KmPackage().apply { functions += helper }, "io.heapy.reflekt.runtime")
            }.validate(op)
            assertTrue(issues().isNotEmpty())
            assertEquals(emptyList(), issues(bridge()))
            for (invalid in listOf(
                bridge().apply { isSuspend = false },
                bridge().apply { returnType = type("kotlin/Unit") },
                bridge().apply { typeParameters.clear() },
                bridge().apply { valueParameters.first().type = type("kotlin/reflect/KClass", variable) },
                bridge().apply { valueParameters.first().type = type(receiverName, string) },
                bridge().apply { valueParameters.first().type = type(receiverName, variable).apply { isNullable = true } },
                bridge().apply { contextParameters += KmValueParameter("owner").apply { type = string } },
                bridge().apply { valueParameters.last().type = type("kotlin/Array", any) },
                bridge().apply { typeParameters.single().upperBounds += string },
                bridge().apply { typeParameters.single().isReified = true },
            )) assertTrue(issues(invalid).isNotEmpty())
        }
    }

    @Test fun erasedListResultsMustPreserveElementTypeAndNullability() {
        val op = OperationRegistry.entries.single { it.surface == Surface.KOTLIN && it.signature.name == "contextParameters" }
        val receiver = type("kotlin/reflect/KCallable").apply { arguments += KmTypeProjection.STAR }
        val property = KmProperty(op.signature.name).apply {
            visibility = Visibility.PUBLIC
            receiverParameterType = receiver
            returnType = type("kotlin/collections/List", parameter)
        }
        fun issues(result: KmType) = ApiSurface().apply {
            members(KmPackage().apply { properties += property }, op.signature.container)
            val helper = function((op.rule as Rule.Helper).function, result, receiver)
            members(KmPackage().apply { functions += helper }, "io.heapy.reflekt.runtime")
        }.validate(op)
        assertEquals(emptyList(), issues(property.returnType))
        for (invalid in listOf(
            type("kotlin/collections/List", type("kotlin/reflect/KType")),
            type("kotlin/collections/List", parameter).apply { isNullable = true },
            type("kotlin/collections/List", type("kotlin/reflect/KParameter").apply { isNullable = true }),
            type("kotlin/collections/List").apply { arguments += KmTypeProjection.STAR },
        )) assertTrue(issues(invalid).isNotEmpty())
    }

    @Test fun getterPreservesReceiverVariablesByPositionNotMetadataId() {
        val op = OperationRegistry.entries.single { (it.rule as? Rule.Helper)?.function == "indexedGetter1" }
        val property = "kotlin/reflect/KProperty1"
        val owner = KmClass().apply {
            name = property
            typeParameters += listOf(generic(3), generic(5))
            properties += KmProperty("getter").apply {
                visibility = Visibility.PUBLIC
                returnType = type("$property.Getter", variable(3), variable(5))
            }
        }
        fun issues(result: KmType) = ApiSurface().apply {
            members(owner, op.signature.container)
            val helper = function("indexedGetter1", result, type(property, variable(0), variable(1)))
            helper.typeParameters += listOf(generic(0), generic(1))
            members(KmPackage().apply { functions += helper }, "io.heapy.reflekt.runtime")
        }.validate(op)
        assertEquals(emptyList(), issues(type("$property.Getter", variable(0), variable(1))))
        assertTrue(issues(type("$property.Getter", variable(1), variable(0))).isNotEmpty())
    }

    @Test fun jvmNameOverloadsCannotShareAnErasedRegistryKey() {
        val file = KmPackage()
        for (argument in listOf(string, parameter))
            file.functions += function("read", string, type("kotlin/collections/List", argument))
        assertFailsWith<IllegalStateException> { ApiSurface().members(file, "kotlin.reflect.full") }
    }

    private fun generic(id: Int = 0) = KmTypeParameter("T$id", id, KmVariance.INVARIANT)
    private fun variable(id: Int) = KmType().apply { classifier = KmClassifier.TypeParameter(id) }

    private fun type(name: String, vararg args: KmType) = KmType().apply {
        classifier = KmClassifier.Class(name)
        for (arg in args) arguments += KmTypeProjection(KmVariance.INVARIANT, arg)
    }

    private fun function(name: String, output: KmType, vararg args: KmType) = KmFunction(name).apply {
        visibility = Visibility.PUBLIC
        returnType = output
        for (arg in args) valueParameters += KmValueParameter("arg").apply {
            type = arg
            if (arg.classifier == array.classifier) varargElementType = any
        }
    }
}
