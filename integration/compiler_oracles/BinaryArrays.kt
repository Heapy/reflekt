package external

import kotlin.reflect.KClass

annotation class Row(val types: Array<KClass<*>>)
annotation class Matrix(val type: KClass<*>, val rows: Array<Row>)

annotation class Layout(
    val axes: Array<KClass<*>> = [Array<String>::class, Array<IntArray>::class],
    val table: Matrix = Matrix(
        rows = [Row([Array<Array<String>>::class, IntArray::class]), Row([Array<IntArray>::class, Array<Int>::class])],
        type = Array<String>::class,
    ),
)
