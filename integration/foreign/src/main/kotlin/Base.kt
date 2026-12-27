package foreign

open class Base {
    open fun format(value: String = "default"): String = error("Expected virtual dispatch")
    open fun route(value: String = "route") = "base:$value"
}

open class UnindexedDefaults {
    open suspend fun narrow(text: String = "inherited") = "base:$text"
    open fun wide(text: String = error("foreign default"), b: Int = 1, c: Int = 2, d: Int = 3) = text + b + c + d
    open suspend fun async(text: String = error("async default"), b: Int = 1, c: Int = 2, d: Int = 3) = text + b + c + d
}
