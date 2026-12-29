package generated.p0

import harness.observe

class Child : Parent<String>()

fun full() {
    observe("p0", "platform") {
        val fn = Child::class.members.single { it.name == "probe" }
        val result = fn.returnType
        listOf(
            fn.parameters[1].type.isMarkedNullable,
            result.isMarkedNullable,
            result.arguments.single().type!!.isMarkedNullable,
            fn.typeParameters.single().upperBounds.single().isMarkedNullable,
        )
    }
}
