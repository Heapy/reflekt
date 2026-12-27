package excluded

import kotlin.reflect.full.*

class Outside : shared.KotlinParent() { fun mine() = 2 }

fun outsideMembers() = Outside::class.members
fun outsideFunctions() = Outside::class.memberFunctions
fun outsideProperties() = Outside::class.memberProperties
fun outsideDeclared() = Outside::class.declaredMembers
fun outsideSingle() = Outside::class.members.single { it.name == "foo" }
