package boundary

class OuterValue(val value: String) {
    inner class Action {
        fun read(
            first: String = "A",
            second: String = first + "B",
            third: String = second + "C",
            label: () -> String = {
                val separate = OuterValue("local")
                separate.value
            },
        ) = "$third/${label()}"
    }
}

fun main() {
    val action = OuterValue("owner").Action()
    val read = OuterValue.Action::class.members.single { it.name == "read" }
    val observed = read.callBy(mapOf(read.parameters.first() to action))
    println("outer.local|${action.read()}|$observed")
}
