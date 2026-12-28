package routes

// A consumer compiled without Reflekt exports overload counts and invokes the zero-argument handler.
fun inspect(receiver: Any, route: String): String {
    val matches = receiver.javaClass.declaredMethods.filter { it.name == route }
    val result = matches.single { it.parameterCount == 0 }.invoke(receiver)
    return "${matches.size}:$result"
}
