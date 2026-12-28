package boundary

import kotlin.reflect.full.*

fun main() {
    val declared = listOf(
        Methods::class.declaredMemberFunctions.size,
        Properties::class.declaredMemberProperties.size,
    )
    val excluded = listOf(
        Methods::class.memberProperties.size,
        Properties::class.memberFunctions.size,
        Methods::class.memberFunctions.size,
        Properties::class.memberProperties.size,
    )
    val inherited = listOf(
        Complete::class.memberFunctions.size,
        Complete::class.memberProperties.size,
        MethodLeaf::class.memberFunctions.size,
        MethodLeaf::class.memberProperties.size,
        PropertyLeaf::class.memberFunctions.size,
        PropertyLeaf::class.memberProperties.size,
    )
    println("binary.parent-rows|$declared|$excluded|$inherited")
}
