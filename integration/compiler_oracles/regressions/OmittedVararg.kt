package boundary

open class Rack<T : CharSequence> {
    fun put(vararg items: T): String = items.javaClass.componentType.simpleName
}

class Labels : Rack<String>()

fun main() {
    val put = Labels::class.members.single { it.name == "put" }
    val owner = put.parameters.first()
    val labels = Labels()
    println("${put.callBy(mapOf(owner to labels))}|${put.call(labels, arrayOf("one"))}")
}
