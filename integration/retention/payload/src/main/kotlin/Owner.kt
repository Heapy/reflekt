package payload

open class Parent<T>(val data: T) {
    fun echo(input: T): T = input
    fun values(): List<T> = listOf(data)
}

class Owner(val tag: String) : Parent<String>(tag) {
    private fun secret(prefix: String = "!") = prefix + tag
}

fun makeOwner(tag: String) = Owner(tag)
