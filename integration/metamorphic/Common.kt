private fun common() {
    val subject = Subject(11)
    observe("p0", "call") {
        val fn = Subject::class.members.single { it.name == "combine" }
        val receiver = fn.parameters.first()
        val label = fn.parameters.single { it.name == "label" }
        val weight = fn.parameters.single { it.name == "weight" }
        listOf(null, "", "word").all { text ->
            listOf(-4, 0, 12).all { n ->
                val positional = fn.call(subject, text, n)
                val named = fn.callBy(mapOf(weight to n, receiver to subject, label to text))
                positional == named && positional == subject.combine(text, n)
            }
        }
    }
    observe("p0", "constructor") {
        val fn = Subject::class.constructors.single()
        val positional = fn.call(17)
        val named = fn.callBy(mapOf(fn.parameters.single() to 17))
        positional.number == named.number && positional.number == 17
    }
    observe("p0", "optional") {
        val fn = Subject::class.members.single { it.name == "plus" }
        val receiver = fn.parameters.first()
        val named = fn.callBy(mapOf(receiver to subject))
        val explicit = fn.callBy(mapOf(receiver to subject, fn.parameters.last() to 7))
        named == explicit && named == fn.call(subject, 7) && named == subject.plus()
    }
    observe("p0", "modifiers") {
        val dynamic = step("type", Subject::class)
        val literal = Subject::class.isFinal
        literal == dynamic.isFinal && literal && !dynamic.isOpen
    }
    observe("p0", "lookup") {
        val type = step("type", Subject::class)
        val value = type.members.single { it.name == "traced" }
            .call(step("receiver", subject), step("argument", 4))
        value == 15
    }
    observe("p0", "construct") {
        val type = step("type", Subject::class)
        val item = type.constructors.single().call(step("argument", 9))
        item.number == 9
    }
    observe("p0", "throws.receiver") {
        val type = step("type", Subject::class)
        type.members.single { it.name == "traced" }.call(badReceiver(), step("unexpected", 1))
    }
    observe("p0", "throws.argument") {
        val type = step("type", Subject::class)
        type.members.single { it.name == "traced" }.call(step("receiver", subject), badArgument())
    }
}
