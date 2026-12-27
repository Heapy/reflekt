package perf

class FunctionOwner(private val number: Int) {
    private fun transform(value: Int) = number + value
}

class PropertyOwner {
    private val secret = 1234
}

internal class RestrictedCalls {
    private val receiver = FunctionOwner(1000)
    private val sample = PropertyOwner()
    private val functions = mirror(receiver.javaClass)
    private val properties = mirror(sample.javaClass)
    private val method = findFunction()
    private val field = findProperty()

    fun findFunction() = functions.members.single { it.name == "transform" }
    fun findProperty() = properties.members.single { it.name == "secret" }
    fun invoke(input: Int) = method.call(receiver, input) as Int
    fun read() = field.call(sample) as Int

    fun verify(engine: String?) {
        if (engine != null) {
            for (handle in listOf(method, field)) {
                check(handle.javaClass.name.startsWith("io.heapy.reflekt.") == engine.startsWith("reflekt")) {
                    "$engine returned ${handle.javaClass.name}"
                }
            }
        }
        checkClosed { invoke(123) }
        checkClosed { read() }
        openAccess(method, true)
        openAccess(field, true)
        check(invoke(123) == 1123 && read() == 1234)
        openAccess(method, false)
        openAccess(field, false)
        checkClosed { invoke(123) }
        checkClosed { read() }
        openAccess(method, true)
        openAccess(field, true)
    }

    private fun checkClosed(action: () -> Int) {
        val error = runCatching(action).exceptionOrNull()
        check(error is IllegalAccessException || error?.cause is IllegalAccessException) { "Expected access failure, got $error" }
    }
}
