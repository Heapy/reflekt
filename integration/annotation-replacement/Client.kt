package frozen

import intermediate.*
import plain.Plain

@Ann @Many("key") class Model
@Ann @Many("key") class Literal
@Ann(Plain(Int::class)) @Many("key", [Plain(Int::class)]) class Explicit

private inline fun observe(block: () -> String): String = try {
    block()
} catch (failure: RuntimeException) {
    "!" + failure.javaClass.simpleName
}

private fun read(tags: List<Annotation>): String {
    val ann = tags.filterIsInstance<Ann>().single()
    val many = tags.filterIsInstance<Many>().single()
    val scalar = observe { ann.box.type.java.name }
    val array = observe { many.boxes.single().type.java.name }
    return listOf(scalar, array, many.name, many.control).joinToString("/")
}

fun main() {
    println("indexed=" + observe { read(Model::class.annotations) })
    println("literal=" + observe { read(Literal::class.annotations) })
    println("explicit=" + observe { read(Explicit::class.annotations) })
}
