import kotlinx.serialization.Serializable

@Serializable
class Demo(val name: String)

fun serializer() = Demo.serializer()
