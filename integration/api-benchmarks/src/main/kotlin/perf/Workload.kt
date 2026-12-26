package perf

class Sample(val number: Int) {
    fun plus(delta: Int = 7) = number + delta
}

// Only the API aliases and Class -> KClass conversion differ across compilations.
internal fun firstUse(type: Class<Sample>, input: Int) = mirror(type).constructors.single().call(input)

internal class Workload(source: Class<Sample>, private val value: Sample) {
    private val type = mirror(source)
    private val ctor = type.constructors.single()
    private val method = type.members.single { it.name == "plus" }
    private val defaults = mapOf(method.parameters.first() to value)

    @Suppress("UNCHECKED_CAST")
    private val property = type.members.single { it.name == "number" } as Property<Sample>

    fun construct(input: Int) = ctor.call(input)
    fun findAndConstruct(input: Int) = type.constructors.single().call(input)
    fun invoke(input: Int) = method.call(value, input) as Int
    fun findAndInvoke(input: Int) = type.members.single { it.name == "plus" }.call(value, input) as Int
    fun invokeDefault() = method.callBy(defaults) as Int
    fun read() = property.get(value)
    fun metadata() = type.isFinal

    fun checkHandles(liteBridge: Boolean) {
        val handles = listOf(type, ctor, method, property)
        check(handles.all { it.javaClass.name.startsWith("io.heapy.reflekt.lite.") == liteBridge }) {
            handles.map { it.javaClass.name }
        }
    }
}
