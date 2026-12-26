package foreign

open class Base {
    open fun format(value: String = "default"): String = error("Expected virtual dispatch")
    open fun route(value: String = "route") = "base:$value"
}
