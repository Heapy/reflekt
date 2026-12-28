import kotlin.reflect.full.declaredMemberExtensionProperties

class Inspector {
    inline val <reified T : Any> T.token get() = T::class
    val <T : Any> T.key get() = this
}

fun main() {
    for (property in Inspector::class.declaredMemberExtensionProperties.sortedBy { it.name }) {
        val parameters = property.typeParameters.map { "${it.name}:${it.isReified}" }
        val getter = property.getter.typeParameters.map { "${it.name}:${it.isReified}" }
        println("${property.name} property=$parameters getter=$getter")
    }
}
