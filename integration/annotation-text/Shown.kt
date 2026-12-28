package shown

import kotlin.reflect.KClass

private var calls = 0

enum class Mode {
    ON {
        override fun toString(): String {
            calls++
            return "custom"
        }
    }
}

class Outer {
    class Inside
    annotation class Plain(val type: KClass<*>, val mode: Mode)
    annotation class Render(val type: KClass<*>, val mode: Mode, val types: Array<KClass<*>>, val modes: Array<Mode>)
}

annotation class Scalar(val value: String)
annotation class Kind(val type: KClass<*>)
annotation class SingleEnum(val mode: Mode)

@Scalar("quoted") class Text
@Kind(Outer.Inside::class) class TypeOnly
@SingleEnum(Mode.ON) class EnumOnly
@Outer.Plain(Outer.Inside::class, Mode.ON) class Plain
@Outer.Render(Outer.Inside::class, Mode.ON, [Array<Outer.Inside>::class, IntArray::class], [Mode.ON]) class Literal
@Outer.Render(Outer.Inside::class, Mode.ON, [Array<Outer.Inside>::class, IntArray::class], [Mode.ON]) class Indexed

fun main() {
    println(Text::class.annotations.single())
    println(TypeOnly::class.annotations.single())
    println(EnumOnly::class.annotations.single())
    println(Plain::class.annotations.single())
    println(Literal::class.annotations.single())
    println(Indexed::class.annotations.single())
    println("enum calls $calls")
}
