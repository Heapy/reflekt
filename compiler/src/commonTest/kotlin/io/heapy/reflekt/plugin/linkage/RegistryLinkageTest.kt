package io.heapy.reflekt.plugin.linkage

import io.heapy.reflekt.plugin.recognition.*
import kotlin.test.*

class RegistryLinkageTest {
    @Test fun anInheritedMemberDoesNotMaskANewOverload() {
        val surface = ApiSurface()
        val parent = "kotlin.reflect.KCallable"
        val child = "kotlin.reflect.KFunction"
        surface.supertypes[child] = listOf(parent)
        val call = Signature(parent, parent, "call", Form.FUNCTION, "*", parameters = listOf(VARARGS))
        val inherited = call.copy(container = child, receiver = child)
        val overload = inherited.copy(parameters = listOf(STRING))
        surface.signatures += listOf(call, inherited, overload)
        assertEquals(listOf(overload), surface.unregistered(setOf(call)))
    }

    @Test fun aHelperMustAcceptTheActualReceiverAndPreserveSuspend() {
        val op = OperationRegistry.entries.single { it.surface == Surface.KOTLIN && it.signature.name == "callSuspend" }
        val s = op.signature
        val bridge = Signature("io.heapy.reflekt.runtime", "", (op.rule as Rule.Helper).function, Form.FUNCTION,
            s.result, s.typeParameters, listOf(s.receiver) + s.parameters, suspending = true)
        val surface = ApiSurface()
        surface.signatures += s
        assertTrue(surface.validate(op).isNotEmpty())
        surface.signatures += bridge
        assertTrue(surface.validate(op).isEmpty())
        for (invalid in listOf(bridge.copy(suspending = false), bridge.copy(result = UNIT),
            bridge.copy(typeParameters = 0), bridge.copy(parameters = listOf(CLASS, VARARGS)))) {
            surface.signatures.remove(bridge)
            surface.signatures += invalid
            assertTrue(surface.validate(op).isNotEmpty())
            surface.signatures.remove(invalid)
        }
    }
}
