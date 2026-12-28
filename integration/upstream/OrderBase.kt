package api

open class OrderBase {
    internal open fun read(key: String) = key
}
interface OrderPort {
    fun read(key: String): String
}
