package boundary

class Handler(val key: String) {
    fun dispatch() = key
}

// Full remains on the classpath while a service migrates its discovery code to Reflekt.
fun main() {
    val type = Handler::class
    val concrete = Handler::class.isFinal
    val methods = type.members.map { it.name }.sorted()
    val arguments = type.constructors.flatMap { it.parameters }.map { it.name }
    val accepts = type.isInstance(Handler("ping"))
    println("migration.handlers|$concrete|$methods|$arguments|$accepts")
}
