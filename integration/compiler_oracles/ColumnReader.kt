package boundary

import external.Header

annotation class Document(val name: String, val header: Header)

@Document("units", Header())
class Register

fun main() {
    val document = Register::class.annotations.filterIsInstance<Document>().single()
    document.header.fields.first().aliases[0] = "changed"
    val fields = document.header.fields.map { it.aliases.joinToString("+") + ":" + it.type.java.name }
    println("binary.labels|${document.name}|$fields")
}
