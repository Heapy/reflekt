package external

import kotlin.reflect.KClass

val initialized = mutableListOf<String>()

enum class Phase {
    INITIAL, FINAL;

    init { initialized += name }
}

annotation class Column(val name: String, val axes: Array<KClass<*>>, val phases: Array<Phase>)

annotation class Sheet(
    val columns: Array<Column> = [
        Column("ids", [Array<String>::class], [Phase.INITIAL]),
        Column("amounts", [Array<Array<Int>>::class, IntArray::class], [Phase.FINAL, Phase.INITIAL]),
    ],
    val labels: Array<String> = ["name", "value"],
    val identity: KClass<*> = Array::class,
)
