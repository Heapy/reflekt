package contract

annotation class Tick(val n: Int)
annotation class Words(vararg val names: String)

class Rows {
    val readOnly = 0
    var mutable = 0

    @property:Tick(1)
    @get:Tick(2)
    @set:Tick(3)
    @setparam:Tick(4)
    var tagged = 0

    fun project(input: Map<String, List<Int>>): List<*> = input.values.toList()
    class Nested
}

fun unitRow() = 0
@Tick(1) fun declared(@Tick(2) value: Int) = value
@Words("left", "right") fun listed() = 0

fun add(value: Int, extra: Int = 0) = value + extra
fun many(vararg values: Int) = values.size

fun constant() = 0
fun explicit() = add(1, 2)
fun omitted() = add(1)
fun array() = many(1, 2, 3)
fun cast(value: Any) = value as String
fun choice(flag: Boolean) = if (flag) declared(1) else declared(2)
fun subject(key: Int) = when (key) {
    0 -> declared(1)
    else -> declared(2)
}

fun variable(): Int {
    val local = declared(2)
    return local
}

fun pending(): Int {
    val local: Int
    local = 2
    return local
}
