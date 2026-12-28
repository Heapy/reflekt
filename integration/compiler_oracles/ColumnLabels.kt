package external

import kotlin.reflect.KClass

annotation class ColumnLabel(val aliases: Array<String>, val type: KClass<*>)
annotation class Header(val fields: Array<ColumnLabel> = [
    ColumnLabel(["id", "key"], Array<Int>::class),
    ColumnLabel(["event"], Array<Array<String>>::class),
])
