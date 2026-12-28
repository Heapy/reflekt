package boundary

import kotlin.reflect.full.declaredMemberExtensionProperties
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.full.memberProperties

class Inspector {
    inline val <reified T : Any> T.token get() = T::class
    inline fun <reified T : Any> token(value: T) = T::class.simpleName + value
    fun count() = 1

    companion object {
        @JvmField val alias = "token"
        @JvmStatic fun total() = 2
    }
}

object Audit {
    @JvmStatic fun read() = "ok"
}

fun main() {
    val properties = Inspector::class.declaredMemberExtensionProperties
    val types = properties.map { "${it.name}:${it.typeParameters.map { p -> p.isReified }}" }
    val methods = Inspector::class.declaredMemberFunctions.map {
        "${it.name}:${it.typeParameters.map { p -> p.isReified }}"
    }.sorted()
    val fields = Inspector.Companion::class.memberProperties.map { it.name }
    val single = Audit::class.declaredMemberFunctions.single()
    val count = Inspector.Companion::class.declaredMemberFunctions.single()
    println("reified.shapes|$types|$methods|$fields|${single.parameters.size}:${single.call(Audit)}|" +
        "${count.parameters.size}:${count.call(Inspector.Companion)}")
}
