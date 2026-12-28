package contract

open class Defaults {
    open fun local(x: Int): Int = x
    open fun two(a: Int = 1, b: Int = 2): Int = a + b
    open fun four(a: Int = 1, b: Int = 2, c: Int = 3, d: Int = 4) = a + b + c + d
}

class Override : Defaults() {
    override fun local(x: Int) = x
    override fun two(a: Int, b: Int) = a + b
    override fun four(a: Int, b: Int, c: Int, d: Int) = a - b + c + d
}

class Inherit : Defaults()

open class Limits {
    // additional suspend overloads here
}
class Edges : Limits()
