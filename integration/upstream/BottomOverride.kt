class Inferred {
    override fun equals(other: Any?) = error("equals")
    override fun hashCode() = error("hashCode")
}

class Explicit {
    override fun equals(other: Any?): Boolean = error("equals")
    override fun hashCode(): Int = error("hashCode")
}

fun main() {
    for (value: Any in listOf(Inferred(), Explicit())) {
        val equals = runCatching { value == Any() }.exceptionOrNull()
        val hash = runCatching { value.hashCode() }.exceptionOrNull()
        println(listOf(value.javaClass.simpleName, equals?.message, hash?.message))
    }
}
