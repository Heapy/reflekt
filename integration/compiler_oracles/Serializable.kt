package boundary

import kotlinx.serialization.Serializable
import kotlin.reflect.KClass

@Serializable
class Reply(val text: String)

private fun dynamic(): KClass<*> = Reply::class

fun main() {
    val writers = dynamic().members.filter { it.name == "write\$Self" }.map { fn ->
        fn.parameters.map { it.kind.name }
    }
    println("serialization.parameters|$writers")
}
