object Fields {
    @JvmField val exposed = 7
    val regular = 8
}

fun main() {
    val type = Fields.javaClass.kotlin
    for (name in listOf("exposed", "regular")) {
        val property = type.members.single { it.name == name }
        val receiver = property.parameters.single()
        fun attempt(run: () -> Any?) = runCatching(run).fold({ it }, { it.javaClass.simpleName })
        println(listOf(name, receiver.kind, attempt { property.call(Fields) },
            attempt { property.call() }, attempt { property.callBy(mapOf(receiver to Fields)) }))
    }
}
