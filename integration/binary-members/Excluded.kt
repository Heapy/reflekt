package excluded

import kotlin.reflect.full.*

class Outside : shared.KotlinParent() { fun mine() = 2 }

fun outsideMembers() = Outside::class.members
fun outsideFunctions() = Outside::class.memberFunctions
fun outsideProperties() = Outside::class.memberProperties
fun outsideDeclared() = Outside::class.declaredMembers
fun outsideSingle() = Outside::class.members.single { it.name == "foo" }

interface OutsideReceiver : shared.ReceiverArgument<String.(Int) -> String>
fun outsideReceiverTypes() = listOf(
    OutsideReceiver::class.supertypes.single { it.arguments.isNotEmpty() },
    OutsideReceiver::class.allSupertypes.single { it.arguments.isNotEmpty() },
).map { it.arguments.single().type!!.hasAnnotation<ExtensionFunctionType>() }

class OutsideMethod : raw.MethodParent()
fun outsideHidden() = OutsideMethod::class.memberFunctions.single { it.name == "hidden" }

interface OutsideMapper : shared.Mapper<String>
