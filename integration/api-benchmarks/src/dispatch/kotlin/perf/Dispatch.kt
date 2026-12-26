package perf

interface Endpoint {
    fun handle(input: Int): Int
}

internal class Route(private val value: Endpoint) {
    private val type = mirror(value.javaClass)
    private val method = type.members.single { it.name == "plus" }
    private val defaults = mapOf(method.parameters.first() to value)
    @Suppress("UNCHECKED_CAST")
    private val number = type.members.single { it.name == "number" } as Property<Endpoint>

    fun direct(input: Int) = value.handle(input)
    fun invoke(input: Int) = method.call(value, input) as Int
    fun findAndInvoke(input: Int) = type.members.single { it.name == "plus" }.call(value, input) as Int
    fun invokeDefault() = method.callBy(defaults) as Int
    fun read() = number.get(value)
}

internal fun routes() = endpoints().map(::Route).toTypedArray()
