package frozen

class Legacy {
    fun version() = "v1"
}

fun libraryHeader(): String = Legacy::class.members.single { it.name == "version" }.call(Legacy()) as String

fun main() { println(libraryHeader()) }
