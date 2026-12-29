package repeatable

@Repeatable private annotation class Hidden(val label: String)
@Repeatable annotation class Visible(val label: String)

class Single { @Hidden("a") fun test() = Unit }
class Public { @Visible("a") @Visible("b") fun test() = Unit }
class Private { @Hidden("a") @Hidden("b") fun test() = Unit }

fun main() {
    for (sample in listOf(Single::class, Public::class, Private::class)) {
        val member = sample.members.single { it.name == "test" }
        println(member.annotations.map {
            when (it) {
                is Hidden -> it.label
                is Visible -> it.label
                else -> error("Unexpected annotation $it")
            }
        })
    }
}
