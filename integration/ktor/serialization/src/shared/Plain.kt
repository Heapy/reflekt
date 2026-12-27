package probe

class SerializationConstructorMarker

class Plain(val mask: Int, val text: String, val marker: SerializationConstructorMarker?) {
    fun `write$Self`(arg: String) = text + arg
}

fun checkPlain() {
    val type = mirror(Plain::class.java)
    val instance = type.constructors.single().call(1, "kept", null)
    val writer = type.members.single { it.name == "write\$Self" }
    check(writer.parameters.map { it.name } == listOf(null, "arg"))
    check(writer.call(instance, "!") == "kept!")
}
