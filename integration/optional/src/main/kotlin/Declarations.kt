package optional

class GoodBefore {
    @foreign.Remote @Deprecated("local") fun kotlinMarker() = Unit
    @foreign.JavaRoute fun javaMarker() = Unit
    fun plain() = 42
    fun plus(delta: Int = 7) = 1000 + delta
    fun unrelated() = foreign.Base()
}
class Unavailable : foreign.Base()
object GoodAfter
fun requiresForeign(input: foreign.Base) = input.toString()
fun available(input: String) = "available $input"
