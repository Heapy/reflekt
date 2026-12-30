package frozen

import intermediate.*
import plain.Plain

@Marker @Tag @Ann @Many("key") class Model
@Tag @Ann @Many("key") class Literal
@Tag(9) @Ann(Plain(Int::class)) @Many("key", [Plain(Int::class)]) class Explicit

@Shift(keep = 11, label = "known") class IndexedShift {
    fun echo(@Shift(keep = 11, label = "known") input: String = "default") = input
}
@Shift class LiteralShift
@Shift("known", 41, 13) class ExplicitShift

annotation class Envelope(val mark: InputMark = InputMark())
class ClientRead {
    @Replaced(DirectSignal.READY) fun read() = "value"
}

class Timed {
    @MethodMark fun read() = "value"
    fun write(@Envelope value: String) = value
}

private fun checkAddedDefaults() {
    val method = cases.forJava(ClientRead::read)
    check(DefaultSequence.events.isEmpty())
    check(plain.only(method) is Replaced)
    println("added-order=${DefaultSequence.events}")
    val owner = Timed()
    val read = cases.forJava(Timed::read)
    val write = cases.forJava(Timed::write)
    check(plain.read(read, owner) == "value")
    val input = plain.invoke(write, owner)
    val afterCalls = Timing.loads
    check(plain.only(read) is MethodMark)
    val afterMethod = Timing.loads
    check((input.annotations.single() as Envelope).mark.annotationClass == InputMark::class)
    println("added-defaults=$afterCalls/$afterMethod/${Timing.loads}")
}

private inline fun observe(block: () -> String): String = try {
    block()
} catch (failure: RuntimeException) {
    "!" + failure.javaClass.simpleName
}

private fun read(tags: List<Annotation>): String {
    val ann = tags.filterIsInstance<Ann>().single()
    val many = tags.filterIsInstance<Many>().single()
    val scalar = observe { ann.box.type.java.name }
    val array = observe { many.boxes.single().type.java.name }
    return listOf(scalar, array, many.name, many.control).joinToString("/")
}

object ParameterClient {
    @JvmStatic fun main(args: Array<String>) {
        val input = plain.invoke(cases.forJava(IndexedShift::echo), IndexedShift())
        val value = try {
            observe { readShift(input.annotations.filterIsInstance<Shift>().single()) }
        } catch (failure: java.lang.reflect.InvocationTargetException) {
            val cause = failure.targetException
            check(cause is java.lang.annotation.IncompleteAnnotationException)
            "!${failure.javaClass.simpleName}/${cause.javaClass.simpleName}"
        }
        println("parameter=$value")
    }
}

fun main() {
    checkAddedDefaults()
    println("shift-indexed=" + observe { readShift(IndexedShift::class.annotations.filterIsInstance<Shift>().single()) })
    println("shift-literal=" + observe { readShift(LiteralShift::class.annotations.filterIsInstance<Shift>().single()) })
    println("shift-explicit=" + observe { readShift(ExplicitShift::class.annotations.filterIsInstance<Shift>().single()) })
    println("indexed=" + observe { read(Model::class.annotations) })
    println("literal=" + observe { read(Literal::class.annotations) })
    println("explicit=" + observe { read(Explicit::class.annotations) })
    println("tag-indexed=" + observe { inspect(Model::class.annotations.filterIsInstance<Tag>().single()) })
    println("tag-literal=" + observe { inspect(Literal::class.annotations.filterIsInstance<Tag>().single()) })
    println("marker=" + observe { value(Model::class.annotations.filterIsInstance<Marker>().single()).toString() })
    println("tag-explicit=" + observe { inspect(Explicit::class.annotations.filterIsInstance<Tag>().single()) })
}
